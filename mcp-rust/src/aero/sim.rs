//! Clean-room 6-DoF rigid-body simulator stepped at Sable's substep cadence.

use serde::{Deserialize, Serialize};

use crate::aero::atmosphere::Atmosphere;
use crate::aero::forces::{
    compute_aerodynamic_impulses, AircraftConfig, ControlInputs, FlightState,
};
use crate::aero::math::{add, cross, mat_vec, norm_sq, scale, sub};

pub const MAX_SUBSTEPS_CAP: u32 = 4000;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct SimConfig {
    pub substeps_per_tick: u32,
    pub ticks: u32,
    pub max_substeps: u32,
    pub sample_stride: u32,
}

impl Default for SimConfig {
    fn default() -> Self {
        Self {
            substeps_per_tick: 2,
            ticks: 20,
            max_substeps: MAX_SUBSTEPS_CAP,
            sample_stride: 1,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct SimSample {
    pub time: f64,
    pub state: FlightState,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct SimResult {
    pub samples: Vec<SimSample>,
    pub final_state: FlightState,
    pub substeps_executed: u32,
}

pub fn simulate_substep(
    cfg: &AircraftConfig,
    atmo: &Atmosphere,
    state: &FlightState,
    inputs: &ControlInputs,
    dt: f64,
) -> FlightState {
    if !cfg.mass.mass.is_finite() || cfg.mass.mass <= 0.0 || !dt.is_finite() || dt <= 0.0 {
        return *state;
    }

    let q = state.orient.normalized();
    let (imp, _) = compute_aerodynamic_impulses(cfg, atmo, state, inputs, dt);

    let damp = 1.0 / (1.0 + atmo.universal_drag * dt);
    let dv_aero_world = scale(q.rotate(imp.linear_plot), 1.0 / cfg.mass.mass);
    let dv_grav_world = scale(atmo.gravity_world, dt);
    let v_next = scale(add(state.vel_world, add(dv_grav_world, dv_aero_world)), damp);

    let omega_plot = q.rotate_inv(state.omega_world);
    let base_omega_plot = add(
        omega_plot,
        mat_vec(cfg.mass.inverse_inertia_plot, imp.angular_plot),
    );
    // Implicit midpoint fixed-point solve keeps gyroscopic rotation energy-conserving.
    let mut omega_iter = base_omega_plot;
    for _ in 0..8 {
        let w_mid = scale(add(omega_plot, omega_iter), 0.5);
        let l_mid = mat_vec(cfg.mass.inertia_plot, w_mid);
        let gyro_impulse = scale(cross(w_mid, l_mid), -dt);
        let next = add(
            base_omega_plot,
            mat_vec(cfg.mass.inverse_inertia_plot, gyro_impulse),
        );
        if norm_sq(sub(next, omega_iter)) <= 1e-28 {
            omega_iter = next;
            break;
        }
        omega_iter = next;
    }
    let omega_plot_next = scale(omega_iter, damp);
    let omega_world_next = q.rotate(omega_plot_next);

    let pos_next = add(
        state.pos_world,
        scale(add(state.vel_world, v_next), 0.5 * dt),
    );
    let orient_next = q.integrate_world_angular(omega_world_next, dt);

    FlightState {
        pos_world: pos_next,
        orient: orient_next,
        vel_world: v_next,
        omega_world: omega_world_next,
    }
}

pub fn simulate(
    cfg: &AircraftConfig,
    atmo: &Atmosphere,
    initial_state: FlightState,
    inputs: &ControlInputs,
    sim_cfg: &SimConfig,
) -> SimResult {
    let substeps_per_tick = sim_cfg.substeps_per_tick.max(1);
    let dt = 0.05 / f64::from(substeps_per_tick);
    let max_substeps = sim_cfg.max_substeps.min(MAX_SUBSTEPS_CAP);
    let total_substeps = sim_cfg
        .ticks
        .saturating_mul(substeps_per_tick)
        .min(max_substeps);
    let stride = sim_cfg.sample_stride.max(1);

    let mut samples = Vec::new();
    let mut state = initial_state;
    samples.push(SimSample { time: 0.0, state });

    for step in 1..=total_substeps {
        state = simulate_substep(cfg, atmo, &state, inputs, dt);
        if step % stride == 0 {
            samples.push(SimSample {
                time: f64::from(step) * dt,
                state,
            });
        }
    }

    SimResult {
        samples,
        final_state: state,
        substeps_executed: total_substeps,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::aero::mass::{aggregate, MassElement};
    use crate::aero::math::Quat;

    fn l_body_cfg() -> AircraftConfig {
        let parts = [[0.5, 100.5, 0.5], [1.5, 100.5, 0.5], [1.5, 101.5, 0.5]].map(|center_plot| {
            MassElement {
                mass: 2.0,
                center_plot,
                inertia_at_center_plot: [
                    [1.0 / 3.0, 0.0, 0.0],
                    [0.0, 1.0 / 3.0, 0.0],
                    [0.0, 0.0, 1.0 / 3.0],
                ],
            }
        });
        AircraftConfig {
            mass: aggregate(&parts).unwrap(),
            sails: vec![],
            propellers: vec![],
            balloons: vec![],
            floating_blocks: vec![],
        }
    }

    #[test]
    fn freefall_matches_damped_recurrence() {
        let cfg = l_body_cfg();
        let atmo = Atmosphere::default_overworld();
        let initial = FlightState {
            pos_world: [0.0, 100.0, 0.0],
            orient: Quat::identity(),
            vel_world: [0.0; 3],
            omega_world: [0.0; 3],
        };
        let sim_cfg = SimConfig {
            substeps_per_tick: 2,
            ticks: 10,
            max_substeps: 4000,
            sample_stride: 1,
        };
        let res = simulate(&cfg, &atmo, initial, &ControlInputs::default(), &sim_cfg);

        let dt = 0.025;
        let damp = 1.0 / (1.0 + 0.09 * dt);
        let mut expected_vy = 0.0;
        let mut expected_y = 100.0;
        for _ in 0..20 {
            let v_prev = expected_vy;
            expected_vy = (expected_vy - 11.0 * dt) * damp;
            expected_y += 0.5 * (v_prev + expected_vy) * dt;
        }
        assert!((res.final_state.vel_world[1] - expected_vy).abs() < 1e-12);
        assert!((res.final_state.pos_world[1] - expected_y).abs() < 1e-12);
    }

    #[test]
    fn matches_native_sable_205_overworld_freefall_calibration() {
        // Measured live on NeoForge 21.1.248 + Sable 2.0.5 + Create 6.0.10 + Aeronautics 1.3.2
        // for a single 2.0 kpg minecraft:stone block freefalling from y = 180.5 for 20 substeps (0.5 s).
        let cfg = AircraftConfig {
            mass: aggregate(&[MassElement {
                mass: 2.0,
                center_plot: [0.5, 180.5, 0.5],
                inertia_at_center_plot: [
                    [1.0 / 3.0, 0.0, 0.0],
                    [0.0, 1.0 / 3.0, 0.0],
                    [0.0, 0.0, 1.0 / 3.0],
                ],
            }])
            .unwrap(),
            sails: vec![],
            propellers: vec![],
            balloons: vec![],
            floating_blocks: vec![],
        };
        let atmo = Atmosphere::default_overworld();
        let initial = FlightState {
            pos_world: [0.5, 180.5, 0.5],
            orient: Quat::identity(),
            vel_world: [0.0; 3],
            omega_world: [0.0; 3],
        };
        let res = simulate(
            &cfg,
            &atmo,
            initial,
            &ControlInputs::default(),
            &SimConfig {
                substeps_per_tick: 2,
                ticks: 10,
                max_substeps: 4000,
                sample_stride: 1,
            },
        );
        // Substep 1 native: y = 180.4963684, vy = -0.27438262
        assert!((res.samples[1].state.vel_world[1] + 0.27438262).abs() < 1e-6);
        assert!((res.samples[1].state.pos_world[1] - 180.4963684).abs() < 5e-4);
        // Substep 20 (0.5 s) native: y = 179.1414948, vy = -5.3721991
        assert!((res.final_state.vel_world[1] + 5.3721991).abs() < 5e-5);
        assert!((res.final_state.pos_world[1] - 179.1414948).abs() < 1e-2);
    }

    #[test]
    fn asymmetric_l_body_exhibits_gyroscopic_coupling() {
        let cfg = l_body_cfg();
        let zero_g_no_drag = Atmosphere {
            gravity_world: [0.0; 3],
            universal_drag: 0.0,
            knots: vec![],
        };
        let initial = FlightState {
            pos_world: [0.0; 3],
            orient: Quat::identity(),
            vel_world: [0.0; 3],
            omega_world: [1.0, 2.0, 0.5],
        };
        let next = simulate_substep(&cfg, &zero_g_no_drag, &initial, &ControlInputs::default(), 0.025);
        // Without external forces, off-axis products of inertia induce non-zero delta_omega in plot space.
        let omega_plot_after = next.orient.rotate_inv(next.omega_world);
        assert!(
            (omega_plot_after[0] - 1.0).abs() > 1e-4
                || (omega_plot_after[1] - 2.0).abs() > 1e-4
                || (omega_plot_after[2] - 0.5).abs() > 1e-4
        );
    }

    #[test]
    fn torque_free_gyro_preserves_rotational_kinetic_energy() {
        let diag_inertia = [[1.0, 0.0, 0.0], [0.0, 2.0, 0.0], [0.0, 0.0, 3.0]];
        let cfg = AircraftConfig {
            mass: aggregate(&[MassElement {
                mass: 4.0,
                center_plot: [0.0; 3],
                inertia_at_center_plot: diag_inertia,
            }])
            .unwrap(),
            sails: vec![],
            propellers: vec![],
            balloons: vec![],
            floating_blocks: vec![],
        };
        let zero_g_no_drag = Atmosphere {
            gravity_world: [0.0; 3],
            universal_drag: 0.0,
            knots: vec![],
        };
        let mut state = FlightState {
            pos_world: [0.0; 3],
            orient: Quat::identity(),
            vel_world: [0.0; 3],
            omega_world: [1.0, 0.0, 1.0],
        };
        let energy = |s: &FlightState| {
            let w = s.orient.rotate_inv(s.omega_world);
            let iw = mat_vec(cfg.mass.inertia_plot, w);
            0.5 * crate::aero::math::dot(w, iw)
        };
        let e0 = energy(&state);
        for _ in 0..200 {
            state = simulate_substep(&cfg, &zero_g_no_drag, &state, &ControlInputs::default(), 0.025);
        }
        let e1 = energy(&state);
        assert!((e1 - e0).abs() < 1e-12, "energy drift: {e0} -> {e1}");
    }

    #[test]
    fn enforces_max_substeps_cap() {
        let cfg = l_body_cfg();
        let atmo = Atmosphere::default_overworld();
        let sim_cfg = SimConfig {
            substeps_per_tick: 10,
            ticks: 1000,
            max_substeps: 999_999,
            sample_stride: 100,
        };
        let res = simulate(
            &cfg,
            &atmo,
            FlightState::default(),
            &ControlInputs::default(),
            &sim_cfg,
        );
        assert_eq!(res.substeps_executed, MAX_SUBSTEPS_CAP);
        assert_eq!(res.samples.len(), 1 + (MAX_SUBSTEPS_CAP / 100) as usize);
    }
}
