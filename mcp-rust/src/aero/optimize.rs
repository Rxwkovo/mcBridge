//! Bounded multi-candidate aerodynamic parameter and layout optimizer.

use anyhow::{Result, bail};
use serde::{Deserialize, Serialize};

use crate::aero::atmosphere::Atmosphere;
use crate::aero::forces::{
    AircraftConfig, BalloonPart, ControlInputs, FlightState, PropellerPart, SailPart,
};
use crate::aero::mass::{self, MassElement, Matrix, Vector};
use crate::aero::math::Quat;
use crate::aero::sim::{self, SimConfig};
use crate::aero::solver;

pub const MAX_OPTIMIZE_CANDIDATES: usize = 256;
pub const MAX_TOP_K: usize = 5;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum OptimizeObjective {
    HoverMinThrottle,
    CruiseMinThrottle,
    CruiseMaxStabilityMargin,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct LayoutConstraints {
    #[serde(default)]
    pub min_stability_margin: f64,
    #[serde(default = "default_max_pitch_deg")]
    pub max_pitch_deg: f64,
    #[serde(default = "default_max_throttle")]
    pub max_throttle: f64,
    #[serde(default = "default_max_added_mass")]
    pub max_added_mass: f64,
}

fn default_max_pitch_deg() -> f64 {
    15.0
}
fn default_max_throttle() -> f64 {
    0.9
}
fn default_max_added_mass() -> f64 {
    100.0
}

impl Default for LayoutConstraints {
    fn default() -> Self {
        Self {
            min_stability_margin: 0.0,
            max_pitch_deg: default_max_pitch_deg(),
            max_throttle: default_max_throttle(),
            max_added_mass: default_max_added_mass(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DesignSpace {
    pub hull_elements: Vec<MassElement>,
    #[serde(default = "default_altitude")]
    pub altitude: f64,
    #[serde(default = "default_forward_speed")]
    pub forward_speed: f64,
    #[serde(default)]
    pub wing_sail_counts: Vec<u32>,
    #[serde(default)]
    pub wing_z_offsets: Vec<f64>,
    #[serde(default)]
    pub tail_sail_counts: Vec<u32>,
    #[serde(default)]
    pub tail_z_arms: Vec<f64>,
    #[serde(default)]
    pub propeller_max_thrusts: Vec<f64>,
    #[serde(default)]
    pub balloon_lift_factors: Vec<f64>,
    #[serde(default = "default_sail_unit_mass")]
    pub sail_unit_mass: f64,
    #[serde(default = "default_propeller_unit_mass")]
    pub propeller_unit_mass: f64,
    #[serde(default = "default_balloon_mass_per_lift")]
    pub balloon_mass_per_lift: f64,
    #[serde(default = "default_top_k")]
    pub top_k: usize,
}

fn default_altitude() -> f64 {
    64.0
}
fn default_forward_speed() -> f64 {
    16.0
}
fn default_sail_unit_mass() -> f64 {
    0.25
}
fn default_propeller_unit_mass() -> f64 {
    1.0
}
fn default_balloon_mass_per_lift() -> f64 {
    0.05
}
fn default_top_k() -> usize {
    3
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct OptimizeRequest {
    pub objective: OptimizeObjective,
    pub design_space: DesignSpace,
    #[serde(default)]
    pub constraints: LayoutConstraints,
    #[serde(default)]
    pub atmosphere: Atmosphere,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LayoutSummary {
    pub wing_sail_count: u32,
    pub wing_z_offset: f64,
    pub tail_sail_count: u32,
    pub tail_z_arm: f64,
    pub propeller_max_thrust: f64,
    pub balloon_lift_factor: f64,
    pub total_mass: f64,
    pub added_mass: f64,
    pub center_of_mass_plot: Vector,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TrimSummary {
    pub converged: bool,
    pub throttle: f64,
    pub pitch_deg: f64,
    pub residual_force_world: Vector,
    pub pitch_torque_plot: f64,
    pub pitch_stability_derivative: f64,
    pub statically_stable: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PerturbationCheck {
    pub initial_pitch_disturbance_deg: f64,
    pub simulated_seconds: f64,
    pub final_pitch_rate_rad_s: f64,
    pub max_abs_pitch_rate_rad_s: f64,
    pub altitude_delta_m: f64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CandidateEvaluation {
    pub rank: usize,
    pub feasible: bool,
    pub score: f64,
    pub layout: LayoutSummary,
    pub trim: TrimSummary,
    pub perturbation_recovery: PerturbationCheck,
    pub constraint_violations: Vec<String>,
    pub uncertainty_notes: Vec<String>,
    pub rationale: String,
    pub aircraft: AircraftConfig,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct OptimizeResult {
    pub evaluated_candidates: usize,
    pub feasible_count: usize,
    pub budget_cap: usize,
    pub truncated_by_budget: bool,
    pub candidates: Vec<CandidateEvaluation>,
}

fn cube_inertia(mass: f64) -> Matrix {
    let i = (mass / 6.0).max(1e-6);
    [[i, 0.0, 0.0], [0.0, i, 0.0], [0.0, 0.0, i]]
}

fn build_sail_pair(
    count: u32,
    x_pos: f64,
    y_pos: f64,
    z_pos: f64,
    unit_mass: f64,
) -> (Vec<SailPart>, Vec<MassElement>) {
    let mut sails = Vec::with_capacity(count as usize);
    let mut elems = Vec::with_capacity(count as usize);
    for idx in 0..count {
        let side = if idx % 2 == 0 { -1.0 } else { 1.0 };
        let span = 1.0 + f64::from(idx / 2);
        // Keep the unpaired sail on the hull centerline.
        let offset = if count % 2 == 1 && idx == count - 1 { 0.0 } else { side * span };
        let pos = [x_pos + offset, y_pos, z_pos];
        sails.push(SailPart::standard(pos, [0.0, -1.0, 0.0]));
        if unit_mass > 0.0 {
            elems.push(MassElement {
                mass: unit_mass,
                center_plot: pos,
                inertia_at_center_plot: cube_inertia(unit_mass),
            });
        }
    }
    (sails, elems)
}

// Perturbation diagnostics do not participate in ranking. Keep only the best
// layouts and simulate them after all candidates have been scored.
struct ScoredLayout {
    score: f64,
    layout: LayoutSummary,
    trim: TrimSummary,
    pitch_rad: f64,
    violations: Vec<String>,
    aircraft: AircraftConfig,
}

impl ScoredLayout {
    fn feasible(&self) -> bool {
        self.violations.is_empty()
    }

    fn finish(self, rank: usize, req: &OptimizeRequest) -> CandidateEvaluation {
        let feasible = self.feasible();
        let Self {
            score,
            layout,
            trim,
            pitch_rad,
            violations,
            aircraft,
        } = self;
        let velocity = if req.objective == OptimizeObjective::HoverMinThrottle {
            [0.0; 3]
        } else {
            [0.0, 0.0, -req.design_space.forward_speed]
        };
        let disturbance_deg = 5.0_f64;
        let sim_start = FlightState {
            pos_world: [0.0, req.design_space.altitude, 0.0],
            orient: Quat::from_euler_yxz(0.0, pitch_rad + disturbance_deg.to_radians(), 0.0),
            vel_world: velocity,
            omega_world: [0.0; 3],
        };
        let sim_res = sim::simulate(
            &aircraft,
            &req.atmosphere,
            sim_start,
            &ControlInputs { throttle: trim.throttle },
            &SimConfig {
                ticks: 20,
                substeps_per_tick: 2,
                sample_stride: 1,
                ..Default::default()
            },
        );
        let max_abs_omega = sim_res
            .samples
            .iter()
            .map(|s| s.state.omega_world[0].abs())
            .fold(0.0_f64, f64::max);
        let perturbation = PerturbationCheck {
            initial_pitch_disturbance_deg: disturbance_deg,
            simulated_seconds: 1.0,
            final_pitch_rate_rad_s: sim_res.final_state.omega_world[0],
            max_abs_pitch_rate_rad_s: max_abs_omega,
            altitude_delta_m: sim_res.final_state.pos_world[1] - req.design_space.altitude,
        };

        let rationale = if feasible {
            format!(
                "Feasible trim at throttle {:.1}%, pitch {:.2} deg, stability d(tau_x)/d(pitch)={:.2} N*m/rad, 1s perturbed |omega_x|_max={:.3} rad/s.",
                trim.throttle * 100.0,
                trim.pitch_deg,
                trim.pitch_stability_derivative,
                max_abs_omega
            )
        } else {
            format!("Infeasible: {}", violations.join("; "))
        };

        CandidateEvaluation {
            rank,
            feasible,
            score,
            layout,
            trim,
            perturbation_recovery: perturbation,
            constraint_violations: violations,
            uncertainty_notes: vec![
                "Trim convergence checks linear force balance only. Inspect pitch torque before flight.".into(),
                "Offline clean-room solver omits block-terrain collisions and attached kinematic contraption hinge limits.".into(),
                "Actual engine assembly inertia may shift slightly if intermediate structural struts are placed.".into(),
            ],
            rationale,
            aircraft,
        }
    }
}

pub fn optimize_layout(req: &OptimizeRequest) -> Result<OptimizeResult> {
    if req.design_space.hull_elements.is_empty() {
        bail!("design_space.hull_elements must not be empty");
    }
    if !req.design_space.altitude.is_finite()
        || !req.design_space.forward_speed.is_finite()
        || req.design_space.forward_speed < 0.0
    {
        bail!("altitude and non-negative forward_speed must be finite");
    }

    let hull_props = mass::aggregate(&req.design_space.hull_elements)
        .map_err(|err| anyhow::anyhow!("invalid hull_elements: {err:?}"))?;
    let hull_com = hull_props.center_plot;

    let is_hover = req.objective == OptimizeObjective::HoverMinThrottle;
    let wing_counts = if req.design_space.wing_sail_counts.is_empty() {
        if is_hover { vec![0] } else { vec![2, 4, 6] }
    } else {
        req.design_space.wing_sail_counts.clone()
    };
    let wing_zs = if req.design_space.wing_z_offsets.is_empty() {
        vec![0.0]
    } else {
        req.design_space.wing_z_offsets.clone()
    };
    let tail_counts = if req.design_space.tail_sail_counts.is_empty() {
        if is_hover { vec![0] } else { vec![1, 2] }
    } else {
        req.design_space.tail_sail_counts.clone()
    };
    let tail_arms = if req.design_space.tail_z_arms.is_empty() {
        if is_hover { vec![0.0] } else { vec![3.0, 5.0] }
    } else {
        req.design_space.tail_z_arms.clone()
    };
    let prop_thrusts = if req.design_space.propeller_max_thrusts.is_empty() {
        vec![150.0, 300.0]
    } else {
        req.design_space.propeller_max_thrusts.clone()
    };
    let balloon_lifts = if req.design_space.balloon_lift_factors.is_empty() {
        vec![0.0]
    } else {
        req.design_space.balloon_lift_factors.clone()
    };

    let keep = req.design_space.top_k.clamp(1, MAX_TOP_K);
    let mut best: Vec<ScoredLayout> = Vec::with_capacity(keep);
    let mut elements = req.design_space.hull_elements.clone();
    let mut evaluated_candidates = 0;
    let mut feasible_count = 0;
    let mut attempts = 0usize;
    let mut truncated_by_budget = false;

    'outer: for &wing_count in &wing_counts {
        if wing_count > 64 {
            bail!("wing_sail_count {wing_count} exceeds max 64");
        }
        for &wing_z in &wing_zs {
            for &tail_count in &tail_counts {
                if tail_count > 64 {
                    bail!("tail_sail_count {tail_count} exceeds max 64");
                }
                for &tail_arm in &tail_arms {
                    for &max_thrust in &prop_thrusts {
                        if !max_thrust.is_finite() || max_thrust <= 0.0 {
                            continue;
                        }
                        for &balloon_lift in &balloon_lifts {
                            if !balloon_lift.is_finite() || balloon_lift < 0.0 {
                                continue;
                            }
                            if attempts >= MAX_OPTIMIZE_CANDIDATES {
                                truncated_by_budget = true;
                                break 'outer;
                            }
                            attempts += 1;

                            elements.truncate(req.design_space.hull_elements.len());
                            let (mut sails, wing_elems) = build_sail_pair(
                                wing_count,
                                hull_com[0],
                                hull_com[1],
                                hull_com[2] + wing_z,
                                req.design_space.sail_unit_mass,
                            );
                            elements.extend(wing_elems);

                            let (tail_sails, tail_elems) = build_sail_pair(
                                tail_count,
                                hull_com[0],
                                hull_com[1],
                                hull_com[2] + tail_arm,
                                req.design_space.sail_unit_mass,
                            );
                            sails.extend(tail_sails);
                            elements.extend(tail_elems);

                            let prop_pos = [hull_com[0], hull_com[1], hull_com[2] - 1.5];
                            let prop = if is_hover {
                                PropellerPart {
                                    pos_plot: hull_com,
                                    block_axis_plot: [0.0, 1.0, 0.0],
                                    thrust_dir_plot: [0.0, 1.0, 0.0],
                                    max_thrust,
                                    inflow_factor: 0.02,
                                }
                            } else {
                                PropellerPart {
                                    pos_plot: prop_pos,
                                    block_axis_plot: [0.0, 0.0, -1.0],
                                    thrust_dir_plot: [0.0, 0.0, -1.0],
                                    max_thrust,
                                    inflow_factor: 0.02,
                                }
                            };
                            if req.design_space.propeller_unit_mass > 0.0 {
                                elements.push(MassElement {
                                    mass: req.design_space.propeller_unit_mass,
                                    center_plot: prop.pos_plot,
                                    inertia_at_center_plot: cube_inertia(
                                        req.design_space.propeller_unit_mass,
                                    ),
                                });
                            }

                            let mut balloons = Vec::new();
                            if balloon_lift > 0.0 {
                                let b_pos = [hull_com[0], hull_com[1] + 2.0, hull_com[2]];
                                balloons.push(BalloonPart {
                                    center_plot: b_pos,
                                    lift_factor: balloon_lift,
                                    capacity: 250.0,
                                    second_moment_plot: [
                                        [20.0, 0.0, 0.0],
                                        [0.0, 20.0, 0.0],
                                        [0.0, 0.0, 20.0],
                                    ],
                                });
                                let b_mass = balloon_lift * req.design_space.balloon_mass_per_lift;
                                if b_mass > 0.0 {
                                    elements.push(MassElement {
                                        mass: b_mass,
                                        center_plot: b_pos,
                                        inertia_at_center_plot: cube_inertia(b_mass),
                                    });
                                }
                            }

                            let Ok(agg) = mass::aggregate(&elements) else {
                                continue;
                            };
                            let added_mass = (agg.mass - hull_props.mass).max(0.0);
                            let cfg = AircraftConfig {
                                mass: agg,
                                sails,
                                propellers: vec![prop],
                                balloons,
                                floating_blocks: vec![],
                            };

                            let mut violations = Vec::new();
                            if added_mass > req.constraints.max_added_mass {
                                violations.push(format!(
                                    "added_mass {added_mass:.2} > {:.2}",
                                    req.constraints.max_added_mass
                                ));
                            }

                            let (trim, pitch_rad) = if is_hover {
                                let h = solver::solve_hover_trim(
                                    &cfg,
                                    &req.atmosphere,
                                    req.design_space.altitude,
                                    Quat::identity(),
                                );
                                let derivative = solver::pitch_derivative(
                                    &cfg, &req.atmosphere, req.design_space.altitude,
                                    0.0, 0.0, h.throttle,
                                );
                                if -derivative < req.constraints.min_stability_margin {
                                    violations.push(format!(
                                        "stability margin {:.3} < {:.3}",
                                        -derivative, req.constraints.min_stability_margin
                                    ));
                                }
                                let t = TrimSummary {
                                    converged: h.converged,
                                    throttle: h.throttle,
                                    pitch_deg: 0.0,
                                    residual_force_world: [0.0, h.vertical_force_residual, 0.0],
                                    pitch_torque_plot: h.net_torque_plot[0],
                                    pitch_stability_derivative: derivative,
                                    statically_stable: derivative < 0.0,
                                };
                                (t, 0.0)
                            } else {
                                let c = solver::solve_cruise_trim(
                                    &cfg,
                                    &req.atmosphere,
                                    req.design_space.altitude,
                                    req.design_space.forward_speed,
                                );
                                let pitch_deg = c.pitch_rad.to_degrees();
                                let t = TrimSummary {
                                    converged: c.converged,
                                    throttle: c.throttle,
                                    pitch_deg,
                                    residual_force_world: c.residual_force_world,
                                    pitch_torque_plot: c.pitch_torque,
                                    pitch_stability_derivative: c.pitch_stability_derivative,
                                    statically_stable: c.statically_stable,
                                };
                                if !c.statically_stable
                                    || -c.pitch_stability_derivative
                                        < req.constraints.min_stability_margin
                                {
                                    violations.push(format!(
                                        "stability margin {:.3} < {:.3}",
                                        -c.pitch_stability_derivative,
                                        req.constraints.min_stability_margin
                                    ));
                                }
                                if pitch_deg.abs() > req.constraints.max_pitch_deg {
                                    violations.push(format!(
                                        "|pitch_deg| {:.2} > {:.2}",
                                        pitch_deg.abs(),
                                        req.constraints.max_pitch_deg
                                    ));
                                }
                                (t, c.pitch_rad)
                            };

                            if !trim.converged {
                                violations.push("trim did not converge within 30 deg / throttle [0,1]".into());
                            }
                            if trim.throttle > req.constraints.max_throttle {
                                violations.push(format!(
                                    "throttle {:.3} > {:.3}",
                                    trim.throttle, req.constraints.max_throttle
                                ));
                            }

                            let feasible = violations.is_empty();
                            let mass_ratio = added_mass / hull_props.mass.max(1.0);
                            let base_score = match req.objective {
                                OptimizeObjective::HoverMinThrottle => {
                                    trim.throttle + 0.01 * mass_ratio
                                }
                                OptimizeObjective::CruiseMinThrottle => {
                                    trim.throttle
                                        + 0.02 * (trim.pitch_deg.abs() / 15.0)
                                        + 0.01 * mass_ratio
                                }
                                OptimizeObjective::CruiseMaxStabilityMargin => {
                                    trim.pitch_stability_derivative + 0.1 * trim.throttle
                                }
                            };
                            let score = if feasible {
                                base_score
                            } else {
                                1000.0 + (violations.len() as f64) * 100.0 + base_score.abs()
                            };

                            evaluated_candidates += 1;
                            feasible_count += usize::from(feasible);
                            // Insert after ties to preserve the enumeration order of a stable sort.
                            let index = best.partition_point(|other| {
                                if other.feasible() == feasible {
                                    other.score.total_cmp(&score).is_le()
                                } else {
                                    other.feasible()
                                }
                            });
                            if index >= keep {
                                continue;
                            }
                            if best.len() == keep {
                                best.pop();
                            }
                            let candidate = ScoredLayout {
                                score,
                                layout: LayoutSummary {
                                    wing_sail_count: wing_count,
                                    wing_z_offset: wing_z,
                                    tail_sail_count: tail_count,
                                    tail_z_arm: tail_arm,
                                    propeller_max_thrust: max_thrust,
                                    balloon_lift_factor: balloon_lift,
                                    total_mass: agg.mass,
                                    added_mass,
                                    center_of_mass_plot: agg.center_plot,
                                },
                                trim,
                                pitch_rad,
                                violations,
                                aircraft: cfg,
                            };
                            best.insert(index, candidate);
                        }
                    }
                }
            }
        }
    }

    let candidates = best
        .into_iter()
        .enumerate()
        .map(|(idx, layout)| layout.finish(idx + 1, req))
        .collect();

    Ok(OptimizeResult {
        evaluated_candidates,
        feasible_count,
        budget_cap: MAX_OPTIMIZE_CANDIDATES,
        truncated_by_budget,
        candidates,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_hull() -> Vec<MassElement> {
        let diag = [[1.0 / 3.0, 0.0, 0.0], [0.0, 1.0 / 3.0, 0.0], [0.0, 0.0, 1.0 / 3.0]];
        vec![
            MassElement {
                mass: 2.0,
                center_plot: [0.5, 0.5, 0.5],
                inertia_at_center_plot: diag,
            },
            MassElement {
                mass: 2.0,
                center_plot: [1.5, 0.5, 0.5],
                inertia_at_center_plot: diag,
            },
        ]
    }

    #[test]
    fn optimizes_cruise_layout_with_static_stability_constraint() {
        let req = OptimizeRequest {
            objective: OptimizeObjective::CruiseMinThrottle,
            design_space: DesignSpace {
                hull_elements: sample_hull(),
                altitude: 64.0,
                forward_speed: 16.0,
                wing_sail_counts: vec![2, 4, 6],
                wing_z_offsets: vec![0.0],
                tail_sail_counts: vec![1, 2],
                tail_z_arms: vec![3.0, 5.0],
                propeller_max_thrusts: vec![200.0, 400.0],
                balloon_lift_factors: vec![0.0],
                sail_unit_mass: 0.25,
                propeller_unit_mass: 1.0,
                balloon_mass_per_lift: 0.05,
                top_k: 3,
            },
            constraints: LayoutConstraints {
                min_stability_margin: 5.0,
                max_pitch_deg: 20.0,
                max_throttle: 0.85,
                max_added_mass: 20.0,
            },
            atmosphere: Atmosphere::default_overworld(),
        };

        let res = optimize_layout(&req).unwrap();
        assert_eq!(res.evaluated_candidates, 24);
        assert!(res.feasible_count > 0);
        assert_eq!(res.candidates.len(), 3);
        let best = &res.candidates[0];
        assert_eq!(best.rank, 1);
        assert!(best.feasible);
        assert!(best.trim.statically_stable);
        assert!(-best.trim.pitch_stability_derivative >= 5.0);
        assert!(!best.uncertainty_notes.is_empty());
    }

    #[test]
    fn sail_layout_follows_hull_centerline() {
        let mut req: OptimizeRequest = serde_json::from_value(serde_json::json!({
            "objective": "cruise_min_throttle",
            "design_space": {
                "hull_elements": sample_hull(), "wing_sail_counts": [4],
                "tail_sail_counts": [1], "tail_z_arms": [3.0],
                "propeller_max_thrusts": [150.0]
            }
        })).unwrap();
        let first = optimize_layout(&req).unwrap().candidates.remove(0);
        for elem in &mut req.design_space.hull_elements {
            elem.center_plot[0] += 128.0;
        }
        let moved = optimize_layout(&req).unwrap().candidates.remove(0);
        let xs: Vec<_> = moved.aircraft.sails.iter().map(|s| s.pos_plot[0]).collect();
        assert_eq!(xs, [128.0, 130.0, 127.0, 131.0, 129.0]);
        assert!((moved.layout.center_of_mass_plot[0] - 129.0).abs() < 1e-10);
        assert!((first.trim.pitch_torque_plot - moved.trim.pitch_torque_plot).abs() < 1e-9);
    }

    #[test]
    fn hover_margin_distinguishes_neutral_and_balloon_layouts() {
        let req: OptimizeRequest = serde_json::from_value(serde_json::json!({
            "objective": "hover_min_throttle",
            "design_space": {
                "hull_elements": sample_hull(), "balloon_lift_factors": [0.0, 1.0],
                "propeller_max_thrusts": [150.0]
            },
            "constraints": {"min_stability_margin": 1.0}
        })).unwrap();
        let result = optimize_layout(&req).unwrap();
        assert_eq!(result.feasible_count, 1);
        assert!(result.candidates[0].trim.statically_stable);
        assert_eq!(result.candidates[0].layout.balloon_lift_factor, 1.0);
        assert!(!result.candidates[1].feasible);
    }

    #[test]
    fn top_k_counts_all_layouts_and_preserves_ties_and_diagnostics() {
        // With no wings, changing the offset identifies equal-score layouts.
        let mut req: OptimizeRequest = serde_json::from_value(serde_json::json!({
            "objective": "hover_min_throttle",
            "design_space": {
                "hull_elements": sample_hull(),
                "wing_z_offsets": [3.0, 1.0, 4.0],
                "propeller_max_thrusts": [10.0, 150.0, 300.0],
                "top_k": 2
            }
        }))
        .unwrap();
        let result = optimize_layout(&req).unwrap();
        assert_eq!((result.evaluated_candidates, result.feasible_count), (9, 6));
        assert_eq!(result.candidates.len(), 2);
        assert!(!result.truncated_by_budget);

        for (idx, offset) in [3.0, 1.0].into_iter().enumerate() {
            let candidate = &result.candidates[idx];
            assert_eq!(candidate.rank, idx + 1);
            assert_eq!(candidate.layout.wing_z_offset, offset);
            assert_eq!(candidate.layout.propeller_max_thrust, 300.0);
            req.design_space.wing_z_offsets = vec![offset];
            req.design_space.propeller_max_thrusts = vec![300.0];
            let mut single = optimize_layout(&req).unwrap().candidates.remove(0);
            single.rank = idx + 1;
            assert_eq!(
                serde_json::to_value(candidate).unwrap(),
                serde_json::to_value(single).unwrap()
            );
        }
    }

    #[test]
    fn top_k_limit_does_not_signal_budget_truncation() {
        let mut req: OptimizeRequest = serde_json::from_value(serde_json::json!({
            "objective": "hover_min_throttle",
            "design_space": {
                "hull_elements": sample_hull(),
                "propeller_max_thrusts": vec![150.0; MAX_OPTIMIZE_CANDIDATES],
                "top_k": 0
            }
        }))
        .unwrap();
        let exact = optimize_layout(&req).unwrap();
        assert_eq!(exact.evaluated_candidates, MAX_OPTIMIZE_CANDIDATES);
        assert_eq!(exact.candidates.len(), 1);
        assert!(!exact.truncated_by_budget);

        req.design_space.top_k = MAX_TOP_K + 1;
        req.design_space.propeller_max_thrusts.push(300.0);
        let capped = optimize_layout(&req).unwrap();
        assert_eq!(capped.feasible_count, MAX_OPTIMIZE_CANDIDATES);
        assert_eq!(capped.candidates.len(), MAX_TOP_K);
        assert!(capped.truncated_by_budget);
        assert_eq!(capped.candidates[0].layout.propeller_max_thrust, 150.0);
    }

    #[test]
    fn enforces_budget_cap_and_reports_infeasible_constraints() {
        let req = OptimizeRequest {
            objective: OptimizeObjective::HoverMinThrottle,
            design_space: DesignSpace {
                hull_elements: sample_hull(),
                altitude: 64.0,
                forward_speed: 0.0,
                wing_sail_counts: vec![0, 2, 4, 6],
                wing_z_offsets: vec![0.0, 1.0, 2.0, 3.0],
                tail_sail_counts: vec![0, 1, 2, 3],
                tail_z_arms: vec![2.0, 4.0, 6.0, 8.0],
                propeller_max_thrusts: vec![10.0, 20.0],
                balloon_lift_factors: vec![0.0],
                sail_unit_mass: 0.25,
                propeller_unit_mass: 1.0,
                balloon_mass_per_lift: 0.05,
                top_k: 2,
            },
            constraints: LayoutConstraints {
                min_stability_margin: 0.0,
                max_pitch_deg: 15.0,
                max_throttle: 0.5,
                max_added_mass: 100.0,
            },
            atmosphere: Atmosphere::default_overworld(),
        };

        let res = optimize_layout(&req).unwrap();
        assert_eq!(res.evaluated_candidates, MAX_OPTIMIZE_CANDIDATES);
        assert!(res.truncated_by_budget);
        assert_eq!(res.feasible_count, 0);
        assert!(!res.candidates[0].feasible);
        assert!(!res.candidates[0].constraint_violations.is_empty());
    }
}
