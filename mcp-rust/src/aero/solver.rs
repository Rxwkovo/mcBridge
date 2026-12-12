//! Clean-room static evaluation, hover trim, cruise trim, and pitch stability solver.
//!
//! Coordinate convention: right-handed Minecraft/JOML coordinates where `+Y` is up,
//! `+X` is right/east, and `-Z` is level forward. Positive pitch rotates nose up
//! (`Quat::from_euler_yxz(0.0, pitch, 0.0)` maps `-Z` toward `+Y`).

use serde::{Deserialize, Serialize};

use crate::aero::atmosphere::Atmosphere;
use crate::aero::forces::{
    AircraftConfig, ControlInputs, FlightState, ForceBreakdown, impulses_with_sails, sail_impulses,
};
use crate::aero::mass::Vector;
use crate::aero::math::{add, norm, scale, Quat};

const DEFAULT_SOLVER_DT: f64 = 0.025;
const MAX_PITCH_RAD: f64 = 30.0 * std::f64::consts::PI / 180.0;
const PITCH_GRID_STEPS: usize = 60;
const BISECT_ITERS: usize = 56;
const STABILITY_DELTA_RAD: f64 = 1e-3;
const CONVERGENCE_FORCE_TOL: f64 = 1e-2;

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct StaticEvaluation {
    pub net_force_world: Vector,
    pub net_torque_plot: Vector,
    pub breakdown: ForceBreakdown,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct HoverTrimResult {
    pub converged: bool,
    pub throttle: f64,
    pub vertical_force_residual: f64,
    pub net_torque_plot: Vector,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct CruiseTrimResult {
    pub converged: bool,
    pub pitch_rad: f64,
    pub throttle: f64,
    pub residual_force_world: Vector,
    pub pitch_torque: f64,
    pub pitch_stability_derivative: f64,
    pub statically_stable: bool,
}

pub fn evaluate_static(
    cfg: &AircraftConfig,
    atmo: &Atmosphere,
    state: &FlightState,
    inputs: &ControlInputs,
    dt: f64,
) -> StaticEvaluation {
    let safe_dt = if dt.is_finite() && dt > 0.0 {
        dt
    } else {
        DEFAULT_SOLVER_DT
    };
    static_evaluator(cfg, atmo, state, safe_dt)(inputs.throttle)
}

fn static_evaluator<'a>(
    cfg: &'a AircraftConfig,
    atmo: &'a Atmosphere,
    state: &'a FlightState,
    dt: f64,
) -> impl Fn(f64) -> StaticEvaluation + 'a {
    let sail = sail_impulses(cfg, atmo, state, dt);
    let orient = state.orient.normalized();
    let gravity_force_world = scale(atmo.gravity_world, cfg.mass.mass);
    // At trim, v + (F_aero + F_grav) * dt / m == v * (1 + universal_drag * dt).
    let drag = scale(state.vel_world, -cfg.mass.mass * atmo.universal_drag);
    move |throttle| {
        let inputs = ControlInputs { throttle };
        let (imp, breakdown) = impulses_with_sails(cfg, atmo, state, &inputs, dt, sail);
        let aero = scale(orient.rotate(imp.linear_plot), 1.0 / dt);
        StaticEvaluation {
            net_force_world: add(add(gravity_force_world, aero), drag),
            net_torque_plot: scale(imp.angular_plot, 1.0 / dt),
            breakdown,
        }
    }
}

/// Finds a root `x in [0.0, 1.0]` for a monotone residual function `f`, guarding exact endpoints.
fn bisect_unit_interval(mut f: impl FnMut(f64) -> f64) -> f64 {
    let f0 = f(0.0);
    if f0 == 0.0 {
        return 0.0;
    }
    let f1 = f(1.0);
    if f1 == 0.0 {
        return 1.0;
    }
    if (f0 < 0.0 && f1 > 0.0) || (f0 > 0.0 && f1 < 0.0) {
        let mut lo = 0.0;
        let mut hi = 1.0;
        let lo_neg = f0 < 0.0;
        for _ in 0..BISECT_ITERS {
            let mid = 0.5 * (lo + hi);
            let fm = f(mid);
            if fm == 0.0 {
                return mid;
            }
            if (fm < 0.0) == lo_neg {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        0.5 * (lo + hi)
    } else if f0.abs() <= f1.abs() {
        0.0
    } else {
        1.0
    }
}

/// Solves hover throttle `[0, 1]` balancing vertical force; `converged` requires full 3D linear force balance.
pub fn solve_hover_trim(
    cfg: &AircraftConfig,
    atmo: &Atmosphere,
    altitude: f64,
    orient: Quat,
) -> HoverTrimResult {
    let state = FlightState {
        pos_world: [0.0, altitude, 0.0],
        orient: orient.normalized(),
        vel_world: [0.0; 3],
        omega_world: [0.0; 3],
    };

    let eval_at = static_evaluator(cfg, atmo, &state, DEFAULT_SOLVER_DT);

    let throttle = bisect_unit_interval(|t| eval_at(t).net_force_world[1]);

    let final_eval = eval_at(throttle);
    let residual_y = final_eval.net_force_world[1];
    let total_force_err = norm(final_eval.net_force_world);
    let weight = cfg.mass.mass * norm(atmo.gravity_world);
    let tol = CONVERGENCE_FORCE_TOL.max(1e-4 * weight);
    HoverTrimResult {
        converged: total_force_err.is_finite() && total_force_err <= tol,
        throttle,
        vertical_force_residual: residual_y,
        net_torque_plot: final_eval.net_torque_plot,
    }
}

fn solve_throttle_for_forward_balance(
    cfg: &AircraftConfig,
    atmo: &Atmosphere,
    altitude: f64,
    forward_speed: f64,
    pitch_rad: f64,
) -> (f64, StaticEvaluation) {
    let state = FlightState {
        pos_world: [0.0, altitude, 0.0],
        orient: Quat::from_euler_yxz(0.0, pitch_rad, 0.0),
        vel_world: [0.0, 0.0, -forward_speed],
        omega_world: [0.0; 3],
    };

    let eval_at = static_evaluator(cfg, atmo, &state, DEFAULT_SOLVER_DT);

    let throttle = bisect_unit_interval(|t| eval_at(t).net_force_world[2]);
    (throttle, eval_at(throttle))
}

/// Solves cruise pitch `[-30 deg, +30 deg]` and throttle `[0, 1]` for 3D linear force equilibrium,
/// and evaluates longitudinal static pitch stability `d(tau_x)/d(pitch)` at trim throttle.
pub fn solve_cruise_trim(
    cfg: &AircraftConfig,
    atmo: &Atmosphere,
    altitude: f64,
    forward_speed: f64,
) -> CruiseTrimResult {
    let step = (2.0 * MAX_PITCH_RAD) / (PITCH_GRID_STEPS as f64);
    let mut best_pitch = 0.0;
    let mut best_throttle = 0.0;
    let mut best_eval = solve_throttle_for_forward_balance(cfg, atmo, altitude, forward_speed, 0.0).1;
    let mut best_err_sq = f64::INFINITY;
    let mut bracket: Option<(f64, f64, bool)> = None;
    let mut prev_pitch = -MAX_PITCH_RAD;
    let (prev_t, prev_eval) =
        solve_throttle_for_forward_balance(cfg, atmo, altitude, forward_speed, prev_pitch);
    let mut prev_fy = prev_eval.net_force_world[1];

    let check_candidate = |p: f64, t: f64, ev: StaticEvaluation, best_p: &mut f64, best_t: &mut f64, best_e: &mut StaticEvaluation, best_sq: &mut f64| {
        let fy = ev.net_force_world[1];
        let fz = ev.net_force_world[2];
        let err_sq = fy * fy + fz * fz;
        if err_sq < *best_sq {
            *best_sq = err_sq;
            *best_p = p;
            *best_t = t;
            *best_e = ev;
        }
    };

    check_candidate(
        prev_pitch,
        prev_t,
        prev_eval,
        &mut best_pitch,
        &mut best_throttle,
        &mut best_eval,
        &mut best_err_sq,
    );

    for i in 1..=PITCH_GRID_STEPS {
        let p = -MAX_PITCH_RAD + (i as f64) * step;
        let (t, ev) = solve_throttle_for_forward_balance(cfg, atmo, altitude, forward_speed, p);
        check_candidate(
            p,
            t,
            ev,
            &mut best_pitch,
            &mut best_throttle,
            &mut best_eval,
            &mut best_err_sq,
        );
        let fy = ev.net_force_world[1];
        if fy == 0.0 {
            bracket = Some((p, p, false));
        } else if (prev_fy < 0.0 && fy > 0.0) || (prev_fy > 0.0 && fy < 0.0) {
            let replace = match bracket {
                None => true,
                Some((b0, b1, _)) => (p.abs() + prev_pitch.abs()) < (b0.abs() + b1.abs()),
            };
            if replace {
                bracket = Some((prev_pitch, p, prev_fy < 0.0));
            }
        }
        prev_pitch = p;
        prev_fy = fy;
    }

    if let Some((mut lo, mut hi, lo_neg)) = bracket {
        if hi > lo {
            for _ in 0..BISECT_ITERS {
                let mid = 0.5 * (lo + hi);
                let (_, ev) =
                    solve_throttle_for_forward_balance(cfg, atmo, altitude, forward_speed, mid);
                let fm = ev.net_force_world[1];
                if fm == 0.0 {
                    lo = mid;
                    hi = mid;
                    break;
                }
                if (fm < 0.0) == lo_neg {
                    lo = mid;
                } else {
                    hi = mid;
                }
            }
        }
        let pitch_mid = 0.5 * (lo + hi);
        let (t_mid, ev_mid) =
            solve_throttle_for_forward_balance(cfg, atmo, altitude, forward_speed, pitch_mid);
        check_candidate(
            pitch_mid,
            t_mid,
            ev_mid,
            &mut best_pitch,
            &mut best_throttle,
            &mut best_eval,
            &mut best_err_sq,
        );
    }

    let d_tau_dpitch = pitch_derivative(cfg, atmo, altitude, forward_speed, best_pitch, best_throttle);

    let weight = cfg.mass.mass * norm(atmo.gravity_world);
    let tol = CONVERGENCE_FORCE_TOL.max(1e-4 * weight);
    let total_force_err = norm(best_eval.net_force_world);
    CruiseTrimResult {
        converged: total_force_err.is_finite() && total_force_err <= tol,
        pitch_rad: best_pitch,
        throttle: best_throttle,
        residual_force_world: best_eval.net_force_world,
        pitch_torque: best_eval.net_torque_plot[0],
        pitch_stability_derivative: d_tau_dpitch,
        statically_stable: d_tau_dpitch < 0.0,
    }
}

/// Central difference in plot pitch at fixed throttle and world velocity.
pub(super) fn pitch_derivative(
    cfg: &AircraftConfig,
    atmo: &Atmosphere,
    altitude: f64,
    forward_speed: f64,
    pitch: f64,
    throttle: f64,
) -> f64 {
    let eval_pitch_torque = |p: f64| {
        let st = FlightState {
            pos_world: [0.0, altitude, 0.0],
            orient: Quat::from_euler_yxz(0.0, p, 0.0),
            vel_world: [0.0, 0.0, -forward_speed],
            omega_world: [0.0; 3],
        };
        evaluate_static(
            cfg,
            atmo,
            &st,
            &ControlInputs { throttle },
            DEFAULT_SOLVER_DT,
        )
        .net_torque_plot[0]
    };
    (eval_pitch_torque(pitch + STABILITY_DELTA_RAD)
        - eval_pitch_torque(pitch - STABILITY_DELTA_RAD))
        / (2.0 * STABILITY_DELTA_RAD)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::aero::forces::{PropellerPart, SailPart};
    use crate::aero::mass::{aggregate, MassElement, MassProperties};

    fn test_mass(mass: f64) -> MassProperties {
        aggregate(&[MassElement {
            mass,
            center_plot: [0.0, 0.0, 0.0],
            inertia_at_center_plot: [[2.0, 0.0, 0.0], [0.0, 2.0, 0.0], [0.0, 0.0, 2.0]],
        }])
        .unwrap()
    }

    #[test]
    fn hover_trim_converges_for_vertical_thruster() {
        let cfg = AircraftConfig {
            mass: test_mass(10.0),
            sails: vec![],
            propellers: vec![PropellerPart {
                pos_plot: [0.0, 0.0, 0.0],
                block_axis_plot: [0.0, 1.0, 0.0],
                thrust_dir_plot: [0.0, 1.0, 0.0],
                max_thrust: 220.0,
                inflow_factor: 0.0,
            }],
            balloons: vec![],
            floating_blocks: vec![],
        };
        let atmo = Atmosphere::default_overworld();
        let res = solve_hover_trim(&cfg, &atmo, 64.0, Quat::identity());
        assert!(res.converged);
        // Weight = 10 * 11 = 110 N, max_thrust = 220 N at P=1.0 -> throttle = 0.5.
        assert!((res.throttle - 0.5).abs() < 1e-6);
        assert!(res.vertical_force_residual.abs() < 1e-4);
    }

    #[test]
    fn cruise_trim_converges_with_statically_stable_tail() {
        // Wing near CoM + horizontal tail aft (+Z) providing negative d(tau_x)/d(pitch).
        let cfg = AircraftConfig {
            mass: test_mass(6.0),
            sails: vec![
                SailPart::standard([-1.0, 0.0, 0.0], [0.0, -1.0, 0.0]),
                SailPart::standard([1.0, 0.0, 0.0], [0.0, -1.0, 0.0]),
                SailPart::standard([-2.0, 0.0, 0.0], [0.0, -1.0, 0.0]),
                SailPart::standard([2.0, 0.0, 0.0], [0.0, -1.0, 0.0]),
                SailPart::standard([-1.0, 0.0, 4.0], [0.0, -1.0, 0.0]),
                SailPart::standard([1.0, 0.0, 4.0], [0.0, -1.0, 0.0]),
            ],
            propellers: vec![PropellerPart {
                pos_plot: [0.0, 0.0, -2.0],
                block_axis_plot: [0.0, 0.0, -1.0],
                thrust_dir_plot: [0.0, 0.0, -1.0],
                max_thrust: 300.0,
                inflow_factor: 0.02,
            }],
            balloons: vec![],
            floating_blocks: vec![],
        };
        let atmo = Atmosphere::default_overworld();
        let res = solve_cruise_trim(&cfg, &atmo, 64.0, 16.0);
        assert!(res.converged, "trim failed: {res:?}");
        assert!(res.throttle > 0.0 && res.throttle < 1.0);
        assert!(res.statically_stable);
        assert!(res.pitch_stability_derivative < 0.0);

        // Trimmed cruise state stays force-balanced on the next simulation substep (including universal_drag).
        let state = FlightState {
            pos_world: [0.0, 64.0, 0.0],
            orient: Quat::from_euler_yxz(0.0, res.pitch_rad, 0.0),
            vel_world: [0.0, 0.0, -16.0],
            omega_world: [0.0; 3],
        };
        let next = crate::aero::sim::simulate_substep(
            &cfg,
            &atmo,
            &state,
            &ControlInputs {
                throttle: res.throttle,
            },
            0.025,
        );
        assert!((next.vel_world[1] - 0.0).abs() < 1e-4);
        assert!((next.vel_world[2] + 16.0).abs() < 1e-4);
    }

    #[test]
    fn bisection_preserves_exact_zero_endpoint_roots() {
        assert_eq!(bisect_unit_interval(|x| -x), 0.0);
        assert_eq!(bisect_unit_interval(|x| 1.0 - x), 1.0);
    }
}
