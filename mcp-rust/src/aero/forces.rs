//! Clean-room aerodynamic, propulsion, buoyancy, and floating-block impulse models.

use serde::{Deserialize, Serialize};

use crate::aero::atmosphere::Atmosphere;
use crate::aero::mass::{MassProperties, Matrix, Vector};
use crate::aero::math::{add, cross, dot, mat_vec, norm, norm_sq, normalize_or_zero, scale, sub, Quat};

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct SailPart {
    pub pos_plot: Vector,
    pub normal_plot: Vector,
    pub k_parallel: f64,
    pub k_0: f64,
    pub k_lift: f64,
}

impl SailPart {
    pub const DEFAULT_K_PARALLEL: f64 = 0.75;
    pub const DEFAULT_K_0: f64 = 0.06888202261;
    pub const DEFAULT_K_LIFT: f64 = 0.475;
    pub const SYMMETRIC_K_PARALLEL: f64 = 1.75;

    pub const fn standard(pos_plot: Vector, normal_plot: Vector) -> Self {
        Self {
            pos_plot,
            normal_plot,
            k_parallel: Self::DEFAULT_K_PARALLEL,
            k_0: Self::DEFAULT_K_0,
            k_lift: Self::DEFAULT_K_LIFT,
        }
    }

    pub const fn symmetric(pos_plot: Vector, normal_plot: Vector) -> Self {
        Self {
            pos_plot,
            normal_plot,
            k_parallel: Self::SYMMETRIC_K_PARALLEL,
            k_0: Self::DEFAULT_K_0,
            k_lift: 0.0,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct PropellerPart {
    pub pos_plot: Vector,
    pub block_axis_plot: Vector,
    pub thrust_dir_plot: Vector,
    pub max_thrust: f64,
    pub inflow_factor: f64,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct BalloonPart {
    pub center_plot: Vector,
    pub lift_factor: f64,
    pub capacity: f64,
    pub second_moment_plot: Matrix,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct FloatingBlockPart {
    pub pos_plot: Vector,
    pub lift_force: f64,
    pub drag_coeff: f64,
    pub scale_with_pressure: bool,
}

impl FloatingBlockPart {
    pub const fn levitite(pos_plot: Vector, lift_force: f64, drag_coeff: f64) -> Self {
        Self {
            pos_plot,
            lift_force,
            drag_coeff,
            scale_with_pressure: false,
        }
    }

    pub const fn simple_drag(pos_plot: Vector, lift_force: f64, drag_coeff: f64) -> Self {
        Self {
            pos_plot,
            lift_force,
            drag_coeff,
            scale_with_pressure: true,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AircraftConfig {
    pub mass: MassProperties,
    pub sails: Vec<SailPart>,
    pub propellers: Vec<PropellerPart>,
    pub balloons: Vec<BalloonPart>,
    pub floating_blocks: Vec<FloatingBlockPart>,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct FlightState {
    pub pos_world: Vector,
    pub orient: Quat,
    pub vel_world: Vector,
    pub omega_world: Vector,
}

impl Default for FlightState {
    fn default() -> Self {
        Self {
            pos_world: [0.0; 3],
            orient: Quat::identity(),
            vel_world: [0.0; 3],
            omega_world: [0.0; 3],
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize, Default)]
pub struct ControlInputs {
    #[serde(default)]
    pub throttle: f64,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize, Default)]
pub struct ImpulseAccumulator {
    pub linear_plot: Vector,
    pub angular_plot: Vector,
}

impl ImpulseAccumulator {
    fn add_assign(&mut self, lin: Vector, ang: Vector) {
        self.linear_plot = add(self.linear_plot, lin);
        self.angular_plot = add(self.angular_plot, ang);
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize, Default)]
pub struct ForceBreakdown {
    pub sail: ImpulseAccumulator,
    pub propeller: ImpulseAccumulator,
    pub balloon: ImpulseAccumulator,
    pub floating_block: ImpulseAccumulator,
}

const BALLOON_PRESSURE_CUTOFF: f64 = 1e-5;
const BALLOON_GRADIENT_DIFF: f64 = 0.1;
const FLOATING_GRAVITY_SQ_CUTOFF: f64 = 1e-5;

#[inline]
fn point_kinematics(
    com_plot: Vector,
    state: &FlightState,
    p_plot: Vector,
) -> (Vector, Vector, f64) {
    let r_plot = sub(p_plot, com_plot);
    let r_world = state.orient.rotate(r_plot);
    let v_world_pt = add(state.vel_world, cross(state.omega_world, r_world));
    let v_plot = state.orient.rotate_inv(v_world_pt);
    let y_world = state.pos_world[1] + r_world[1];
    (r_plot, v_plot, y_world)
}

/// Computes plot-space impulses over substep `dt` for all aircraft subsystems (excluding gravity).
pub fn compute_aerodynamic_impulses(
    cfg: &AircraftConfig,
    atmo: &Atmosphere,
    state: &FlightState,
    inputs: &ControlInputs,
    dt: f64,
) -> (ImpulseAccumulator, ForceBreakdown) {
    if !dt.is_finite() || dt <= 0.0 {
        return Default::default();
    }
    let sail = sail_impulses(cfg, atmo, state, dt);
    impulses_with_sails(cfg, atmo, state, inputs, dt, sail)
}

// At fixed state and positive dt, changing the throttle cannot change sail loads.
pub(super) fn sail_impulses(
    cfg: &AircraftConfig,
    atmo: &Atmosphere,
    state: &FlightState,
    dt: f64,
) -> ImpulseAccumulator {
    let mut total = ImpulseAccumulator::default();
    let com = cfg.mass.center_plot;
    for sail in &cfg.sails {
        let (r_plot, v_plot, y_world) = point_kinematics(com, state, sail.pos_plot);
        let p = atmo.pressure_at(y_world);
        if p <= 0.0 {
            continue;
        }
        let n = normalize_or_zero(sail.normal_plot);
        let d_par = scale(n, dot(n, v_plot) * sail.k_parallel * p * dt);
        let d_0 = scale(v_plot, sail.k_0 * p * dt);
        // Non-orthogonal effective velocity retains normal motion in Sable's lift evaluation.
        let v_eff_norm = norm(sub(v_plot, d_par));
        let lift = scale(n, v_eff_norm * sail.k_lift * p * dt);
        let impulse = scale(add(add(d_par, d_0), lift), -1.0);
        let torque = cross(r_plot, impulse);
        total.add_assign(impulse, torque);
    }
    total
}

pub(super) fn impulses_with_sails(
    cfg: &AircraftConfig,
    atmo: &Atmosphere,
    state: &FlightState,
    inputs: &ControlInputs,
    dt: f64,
    sail: ImpulseAccumulator,
) -> (ImpulseAccumulator, ForceBreakdown) {
    let mut total = sail;
    let mut breakdown = ForceBreakdown {
        sail,
        ..Default::default()
    };
    let com = cfg.mass.center_plot;
    let throttle = inputs.throttle.clamp(0.0, 1.0);
    let g_sq = norm_sq(atmo.gravity_world);
    let g_local = state.orient.rotate_inv(atmo.gravity_world);

    for prop in &cfg.propellers {
        let (r_plot, v_plot, y_world) = point_kinematics(com, state, prop.pos_plot);
        let p = atmo.pressure_at(y_world);
        if p <= 0.0 {
            continue;
        }
        let axis = normalize_or_zero(prop.block_axis_plot);
        let dir = normalize_or_zero(prop.thrust_dir_plot);
        let v_axial = dot(v_plot, axis);
        let inflow_scale = (1.0 - prop.inflow_factor * v_axial).max(0.0);
        let mag = prop.max_thrust * throttle * p * inflow_scale * dt;
        let impulse = scale(dir, mag);
        let torque = cross(r_plot, impulse);
        breakdown.propeller.add_assign(impulse, torque);
        total.add_assign(impulse, torque);
    }

    if g_sq.is_finite() && g_sq > 0.0 {
        for balloon in &cfg.balloons {
            let (r_plot, _v_plot, y_world) = point_kinematics(com, state, balloon.center_plot);
            let p = atmo.pressure_at(y_world);
            if p < BALLOON_PRESSURE_CUTOFF || balloon.capacity <= 0.0 {
                continue;
            }
            let buoyancy_dir_impulse = scale(g_local, -balloon.lift_factor * dt);
            let impulse = scale(buoyancy_dir_impulse, p);
            let grad_p_local = state
                .orient
                .rotate_inv(atmo.pressure_gradient_world(y_world, BALLOON_GRADIENT_DIFF));
            let effective_arm = add(
                scale(r_plot, p),
                scale(
                    mat_vec(balloon.second_moment_plot, grad_p_local),
                    1.0 / balloon.capacity,
                ),
            );
            let torque = cross(effective_arm, buoyancy_dir_impulse);
            breakdown.balloon.add_assign(impulse, torque);
            total.add_assign(impulse, torque);
        }
    }

    if g_sq.is_finite() && g_sq > FLOATING_GRAVITY_SQ_CUTOFF {
        let up_local = scale(g_local, -1.0 / g_sq.sqrt());
        for fb in &cfg.floating_blocks {
            let (r_plot, v_plot, y_world) = point_kinematics(com, state, fb.pos_plot);
            let p_scale = if fb.scale_with_pressure {
                atmo.pressure_at(y_world)
            } else {
                1.0
            };
            if p_scale <= 0.0 {
                continue;
            }
            let lift_impulse = scale(up_local, fb.lift_force * p_scale * dt);
            let drag_impulse = scale(v_plot, -fb.drag_coeff * p_scale * dt);
            let impulse = add(lift_impulse, drag_impulse);
            let torque = cross(r_plot, impulse);
            breakdown.floating_block.add_assign(impulse, torque);
            total.add_assign(impulse, torque);
        }
    }

    (total, breakdown)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::aero::mass::{aggregate, MassElement};

    fn single_box_mass(mass: f64) -> MassProperties {
        aggregate(&[MassElement {
            mass,
            center_plot: [0.0, 0.0, 0.0],
            inertia_at_center_plot: [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]],
        }])
        .unwrap()
    }

    fn base_cfg() -> AircraftConfig {
        AircraftConfig {
            mass: single_box_mass(10.0),
            sails: vec![],
            propellers: vec![],
            balloons: vec![],
            floating_blocks: vec![],
        }
    }

    #[test]
    fn sail_produces_non_orthogonal_lift_and_vacuum_zeros() {
        let mut cfg = base_cfg();
        cfg.sails
            .push(SailPart::standard([0.0, 0.0, 0.0], [0.0, -1.0, 0.0]));

        let atmo = Atmosphere::default_overworld();
        let state = FlightState {
            pos_world: [0.0, 64.0, 0.0],
            orient: Quat::identity(),
            vel_world: [0.0, -5.0, 0.0], // purely parallel to normal (0, -1, 0)
            omega_world: [0.0; 3],
        };
        let dt = 0.025;
        let (imp, _) =
            compute_aerodynamic_impulses(&cfg, &atmo, &state, &ControlInputs::default(), dt);

        // Even pure normal velocity retains (1 - k_parallel * P * dt) * v in lift term.
        let p = 1.0;
        let expected_d_par = 5.0 * SailPart::DEFAULT_K_PARALLEL * p * dt;
        let v_eff = 5.0 - expected_d_par;
        let expected_lift = v_eff * SailPart::DEFAULT_K_LIFT * p * dt;
        let expected_d0 = 5.0 * SailPart::DEFAULT_K_0 * p * dt;
        // n = (0, -1, 0), v = (0, -5, 0) -> d_par along -Y, d0 along -Y, lift along -Y -> -sum along +Y.
        let expected_y = expected_d_par + expected_d0 + expected_lift;
        assert!((imp.linear_plot[1] - expected_y).abs() < 1e-12);

        // Symmetric sail zeroes k_lift.
        let mut sym_cfg = base_cfg();
        sym_cfg
            .sails
            .push(SailPart::symmetric([0.0, 0.0, 0.0], [0.0, -1.0, 0.0]));
        let (sym_imp, _) =
            compute_aerodynamic_impulses(&sym_cfg, &atmo, &state, &ControlInputs::default(), dt);
        let expected_sym_y = 5.0 * (SailPart::SYMMETRIC_K_PARALLEL + SailPart::DEFAULT_K_0) * p * dt;
        assert!((sym_imp.linear_plot[1] - expected_sym_y).abs() < 1e-12);

        // Vacuum zeroes sail forces.
        let vac_state = FlightState {
            pos_world: [0.0, 400.0, 0.0],
            ..state
        };
        let (vac_imp, _) =
            compute_aerodynamic_impulses(&cfg, &atmo, &vac_state, &ControlInputs::default(), dt);
        assert_eq!(vac_imp.linear_plot, [0.0; 3]);
    }

    #[test]
    fn propeller_inflow_axis_differs_from_tilted_thrust_dir() {
        let mut cfg = base_cfg();
        cfg.propellers.push(PropellerPart {
            pos_plot: [0.0, 0.0, 0.0],
            block_axis_plot: [0.0, 0.0, -1.0],
            thrust_dir_plot: [0.0, 0.5, -(0.75_f64).sqrt()],
            max_thrust: 100.0,
            inflow_factor: 0.05,
        });
        let atmo = Atmosphere::default_overworld();
        let state = FlightState {
            pos_world: [0.0, 64.0, 0.0],
            orient: Quat::identity(),
            vel_world: [0.0, 0.0, -10.0],
            omega_world: [0.0; 3],
        };
        let dt = 0.025;
        let (imp, _) = compute_aerodynamic_impulses(
            &cfg,
            &atmo,
            &state,
            &ControlInputs { throttle: 0.8 },
            dt,
        );
        // v_axial = dot((0,0,-10), (0,0,-1)) = +10 -> inflow_scale = 1 - 0.5 = 0.5.
        let expected_mag = 100.0 * 0.8 * 1.0 * 0.5 * dt;
        assert!((norm(imp.linear_plot) - expected_mag).abs() < 1e-12);
        assert!((imp.linear_plot[1] - 0.5 * expected_mag).abs() < 1e-12);

        // Vacuum cutoff.
        let (vac, _) = compute_aerodynamic_impulses(
            &cfg,
            &Atmosphere::vacuum(),
            &state,
            &ControlInputs { throttle: 1.0 },
            dt,
        );
        assert_eq!(vac.linear_plot, [0.0; 3]);
    }

    #[test]
    fn balloon_buoyancy_gradient_torque_and_guards() {
        let mut cfg = base_cfg();
        cfg.balloons.push(BalloonPart {
            center_plot: [0.0, 0.0, 0.0],
            lift_factor: 10.0,
            capacity: 100.0,
            second_moment_plot: [
                [0.0, 0.0, 0.0],
                [0.0, 50.0, 40.0],
                [0.0, 40.0, 50.0],
            ],
        });
        let atmo = Atmosphere::default_overworld();
        let state = FlightState {
            pos_world: [0.0, 64.0, 0.0],
            orient: Quat::identity(),
            vel_world: [0.0; 3],
            omega_world: [0.0; 3],
        };
        let dt = 0.025;
        let (imp, _) =
            compute_aerodynamic_impulses(&cfg, &atmo, &state, &ControlInputs::default(), dt);
        assert!(imp.linear_plot[1] > 0.0);
        // Non-zero off-diagonal M2 coupled with dP/dy < 0 yields non-zero torque around X even at CoM!
        assert!(imp.angular_plot[0].abs() > 1e-6);

        // Cutoff at P < 1e-5.
        let near_vac = Atmosphere {
            gravity_world: [0.0, -11.0, 0.0],
            universal_drag: 0.09,
            knots: vec![crate::aero::atmosphere::PressureKnot {
                altitude: 0.0,
                value: 0.9e-5,
                slope: 0.0,
            }],
        };
        let (cut, _) =
            compute_aerodynamic_impulses(&cfg, &near_vac, &state, &ControlInputs::default(), dt);
        assert_eq!(cut.linear_plot, [0.0; 3]);
        assert_eq!(cut.angular_plot, [0.0; 3]);

        // Zero capacity skips balloon force and torque cleanly without NaN.
        cfg.balloons[0].capacity = 0.0;
        let (zero_cap, _) =
            compute_aerodynamic_impulses(&cfg, &atmo, &state, &ControlInputs::default(), dt);
        assert_eq!(zero_cap.linear_plot, [0.0; 3]);
        assert_eq!(zero_cap.angular_plot, [0.0; 3]);
    }

    #[test]
    fn floating_block_levitite_vs_simple_drag_and_zero_gravity_guard() {
        let mut lev_cfg = base_cfg();
        lev_cfg
            .floating_blocks
            .push(FloatingBlockPart::levitite([0.0; 3], 20.0, 2.0));
        let mut drag_cfg = base_cfg();
        drag_cfg
            .floating_blocks
            .push(FloatingBlockPart::simple_drag([0.0; 3], 20.0, 2.0));

        let vac = Atmosphere::vacuum();
        let state = FlightState {
            pos_world: [0.0, 64.0, 0.0],
            orient: Quat::identity(),
            vel_world: [1.0, 0.0, 0.0],
            omega_world: [0.0; 3],
        };
        let dt = 0.025;

        let (lev_vac, _) =
            compute_aerodynamic_impulses(&lev_cfg, &vac, &state, &ControlInputs::default(), dt);
        assert!((lev_vac.linear_plot[1] - 20.0 * dt).abs() < 1e-12);
        assert!((lev_vac.linear_plot[0] + 2.0 * dt).abs() < 1e-12);

        let (drag_vac, _) =
            compute_aerodynamic_impulses(&drag_cfg, &vac, &state, &ControlInputs::default(), dt);
        assert_eq!(drag_vac.linear_plot, [0.0; 3]);

        // Low gravity guard prevents NaN or inversion.
        let low_g = Atmosphere {
            gravity_world: [0.0, -1e-4, 0.0],
            universal_drag: 0.09,
            knots: vec![],
        };
        let (low_g_res, _) =
            compute_aerodynamic_impulses(&lev_cfg, &low_g, &state, &ControlInputs::default(), dt);
        assert_eq!(low_g_res.linear_plot, [0.0; 3]);
    }
}
