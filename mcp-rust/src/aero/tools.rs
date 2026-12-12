//! JSON-deserialized local MCP tool dispatchers for the clean-room aero solver and 6-DoF simulator.

use anyhow::{Context, Result, bail};
use serde::Deserialize;
use serde_json::Value;

use crate::aero::{
    atmosphere::{Atmosphere, PressureKnot},
    forces::{
        AircraftConfig, BalloonPart, ControlInputs, FlightState, FloatingBlockPart,
        PropellerPart, SailPart,
    },
    mass::{self, MassElement, MassProperties, Vector},
    math::Quat,
    optimize::{self, OptimizeRequest},
    sim::{self, SimConfig},
    solver,
};

#[derive(Debug, Deserialize)]
struct SailInput {
    pos_plot: Vector,
    normal_plot: Vector,
    #[serde(default)]
    k_parallel: Option<f64>,
    #[serde(default)]
    k_0: Option<f64>,
    #[serde(default)]
    k_lift: Option<f64>,
    #[serde(default)]
    symmetric: bool,
}

impl SailInput {
    fn resolve(self) -> SailPart {
        let mut base = if self.symmetric {
            SailPart::symmetric(self.pos_plot, self.normal_plot)
        } else {
            SailPart::standard(self.pos_plot, self.normal_plot)
        };
        if let Some(v) = self.k_parallel {
            base.k_parallel = v;
        }
        if let Some(v) = self.k_0 {
            base.k_0 = v;
        }
        if let Some(v) = self.k_lift {
            base.k_lift = v;
        }
        base
    }
}

#[derive(Debug, Deserialize)]
struct FloatingBlockInput {
    pos_plot: Vector,
    lift_force: f64,
    drag_coeff: f64,
    #[serde(default)]
    scale_with_pressure: Option<bool>,
}

impl FloatingBlockInput {
    fn resolve(self) -> FloatingBlockPart {
        FloatingBlockPart {
            pos_plot: self.pos_plot,
            lift_force: self.lift_force,
            drag_coeff: self.drag_coeff,
            scale_with_pressure: self.scale_with_pressure.unwrap_or(false),
        }
    }
}

#[derive(Debug, Deserialize)]
struct AircraftInput {
    #[serde(default)]
    mass: Option<MassProperties>,
    #[serde(default)]
    mass_elements: Option<Vec<MassElement>>,
    #[serde(default)]
    sails: Vec<SailInput>,
    #[serde(default)]
    propellers: Vec<PropellerPart>,
    #[serde(default)]
    balloons: Vec<BalloonPart>,
    #[serde(default)]
    floating_blocks: Vec<FloatingBlockInput>,
}

impl AircraftInput {
    fn resolve(self) -> Result<AircraftConfig> {
        let resolved_mass = match (self.mass, self.mass_elements) {
            (Some(props), _) => props,
            (None, Some(elements)) => {
                mass::aggregate(&elements).map_err(|err| anyhow::anyhow!("Invalid mass_elements: {err:?}"))?
            }
            (None, None) => bail!("aircraft requires either mass or mass_elements"),
        };
        if !resolved_mass.mass.is_finite() || resolved_mass.mass <= 0.0 {
            bail!("aircraft mass must be positive and finite");
        }
        Ok(AircraftConfig {
            mass: resolved_mass,
            sails: self.sails.into_iter().map(SailInput::resolve).collect(),
            propellers: self.propellers,
            balloons: self.balloons,
            floating_blocks: self
                .floating_blocks
                .into_iter()
                .map(FloatingBlockInput::resolve)
                .collect(),
        })
    }
}

#[derive(Debug, Deserialize, Default)]
struct AtmosphereInput {
    #[serde(default)]
    gravity_world: Option<Vector>,
    #[serde(default)]
    universal_drag: Option<f64>,
    #[serde(default)]
    knots: Option<Vec<PressureKnot>>,
}

impl AtmosphereInput {
    fn resolve(self) -> Result<Atmosphere> {
        let mut atmo = Atmosphere::default_overworld();
        if let Some(g) = self.gravity_world {
            atmo.gravity_world = g;
        }
        if let Some(d) = self.universal_drag {
            atmo.universal_drag = d;
        }
        if let Some(k) = self.knots {
            if k.is_empty() || k.windows(2).any(|pair| pair[0].altitude >= pair[1].altitude) {
                bail!("atmosphere.knots must have strictly increasing altitudes");
            }
            atmo.knots = k;
        }
        Ok(atmo)
    }
}

#[derive(Debug, Deserialize)]
struct FlightStateInput {
    pos_world: Vector,
    #[serde(default)]
    orient: Quat,
    #[serde(default)]
    vel_world: Vector,
    #[serde(default)]
    omega_world: Vector,
}

impl Default for FlightStateInput {
    fn default() -> Self {
        Self {
            pos_world: [0.0; 3],
            orient: Quat::identity(),
            vel_world: [0.0; 3],
            omega_world: [0.0; 3],
        }
    }
}

fn checked_orientation(q: Quat) -> Result<Quat> {
    let norm_sq = q.norm_sq();
    if !norm_sq.is_finite() || norm_sq <= 1e-30 {
        bail!("orient must be a nonzero finite quaternion");
    }
    Ok(q.normalized())
}

impl TryFrom<FlightStateInput> for FlightState {
    type Error = anyhow::Error;

    fn try_from(v: FlightStateInput) -> Result<Self> {
        Ok(Self {
            pos_world: v.pos_world,
            orient: checked_orientation(v.orient)?,
            vel_world: v.vel_world,
            omega_world: v.omega_world,
        })
    }
}

#[derive(Debug, Deserialize)]
struct EvaluateStaticArgs {
    aircraft: AircraftInput,
    #[serde(default)]
    atmosphere: AtmosphereInput,
    state: FlightStateInput,
    #[serde(default)]
    inputs: ControlInputs,
    #[serde(default)]
    dt: Option<f64>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "lowercase")]
enum TrimMode {
    Hover,
    Cruise,
}

#[derive(Debug, Deserialize)]
struct SolveTrimArgs {
    mode: TrimMode,
    aircraft: AircraftInput,
    #[serde(default)]
    atmosphere: AtmosphereInput,
    altitude: f64,
    #[serde(default)]
    orient: Quat,
    #[serde(default)]
    forward_speed: Option<f64>,
}

#[derive(Debug, Deserialize, Default)]
struct SimConfigInput {
    #[serde(default)]
    substeps_per_tick: Option<u32>,
    #[serde(default)]
    ticks: Option<u32>,
    #[serde(default)]
    max_substeps: Option<u32>,
    #[serde(default)]
    sample_stride: Option<u32>,
}

impl SimConfigInput {
    fn resolve(self) -> SimConfig {
        let def = SimConfig::default();
        SimConfig {
            substeps_per_tick: self.substeps_per_tick.unwrap_or(def.substeps_per_tick),
            ticks: self.ticks.unwrap_or(def.ticks),
            max_substeps: self.max_substeps.unwrap_or(def.max_substeps),
            sample_stride: self.sample_stride.unwrap_or(def.sample_stride),
        }
    }
}

#[derive(Debug, Deserialize)]
struct SimulateArgs {
    aircraft: AircraftInput,
    #[serde(default)]
    atmosphere: AtmosphereInput,
    #[serde(default)]
    initial_state: FlightStateInput,
    #[serde(default)]
    inputs: ControlInputs,
    #[serde(default)]
    sim_config: SimConfigInput,
}

#[derive(Debug, Deserialize)]
struct OptimizeLayoutArgs {
    objective: optimize::OptimizeObjective,
    design_space: optimize::DesignSpace,
    #[serde(default)]
    constraints: optimize::LayoutConstraints,
    #[serde(default)]
    atmosphere: AtmosphereInput,
}

pub fn dispatch(name: &str, args: &Value) -> Result<Value> {
    match name {
        "aero_evaluate_static" => {
            let parsed =
                EvaluateStaticArgs::deserialize(args).context("invalid aero_evaluate_static args")?;
            let cfg = parsed.aircraft.resolve()?;
            let atmo = parsed.atmosphere.resolve()?;
            let state = FlightState::try_from(parsed.state)?;
            let res = solver::evaluate_static(
                &cfg,
                &atmo,
                &state,
                &parsed.inputs,
                parsed.dt.unwrap_or(0.025),
            );
            Ok(serde_json::to_value(res)?)
        }
        "aero_solve_trim" => {
            let parsed =
                SolveTrimArgs::deserialize(args).context("invalid aero_solve_trim args")?;
            let cfg = parsed.aircraft.resolve()?;
            let atmo = parsed.atmosphere.resolve()?;
            match parsed.mode {
                TrimMode::Hover => {
                    let res = solver::solve_hover_trim(&cfg, &atmo, parsed.altitude, checked_orientation(parsed.orient)?);
                    Ok(serde_json::to_value(res)?)
                }
                TrimMode::Cruise => {
                    let speed = parsed
                        .forward_speed
                        .context("forward_speed is required when mode=\"cruise\"")?;
                    let res = solver::solve_cruise_trim(&cfg, &atmo, parsed.altitude, speed);
                    Ok(serde_json::to_value(res)?)
                }
            }
        }
        "aero_simulate" => {
            let parsed =
                SimulateArgs::deserialize(args).context("invalid aero_simulate args")?;
            let cfg = parsed.aircraft.resolve()?;
            let atmo = parsed.atmosphere.resolve()?;
            let state = FlightState::try_from(parsed.initial_state)?;
            let sim_cfg = parsed.sim_config.resolve();
            let res = sim::simulate(&cfg, &atmo, state, &parsed.inputs, &sim_cfg);
            Ok(serde_json::to_value(res)?)
        }
        "aero_optimize_layout" => {
            let parsed =
                OptimizeLayoutArgs::deserialize(args).context("invalid aero_optimize_layout args")?;
            let req = OptimizeRequest {
                objective: parsed.objective,
                design_space: parsed.design_space,
                constraints: parsed.constraints,
                atmosphere: parsed.atmosphere.resolve()?,
            };
            let res = optimize::optimize_layout(&req)?;
            Ok(serde_json::to_value(res)?)
        }
        _ => bail!("Unknown aero tool: {name}"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn l_body_elements_json() -> Value {
        let diag = [[1.0 / 3.0, 0.0, 0.0], [0.0, 1.0 / 3.0, 0.0], [0.0, 0.0, 1.0 / 3.0]];
        json!([
            { "mass": 2.0, "center_plot": [0.5, 100.5, 0.5], "inertia_at_center_plot": diag },
            { "mass": 2.0, "center_plot": [1.5, 100.5, 0.5], "inertia_at_center_plot": diag },
            { "mass": 2.0, "center_plot": [1.5, 101.5, 0.5], "inertia_at_center_plot": diag }
        ])
    }

    #[test]
    fn validates_state_and_atmosphere_and_defaults_empty_controls() {
        let mut args = json!({
            "aircraft": {"mass_elements": l_body_elements_json()},
            "state": {"pos_world": [0, 64, 0]}
        });
        let run = |v: &Value| dispatch("aero_evaluate_static", v);
        let default_eval = run(&args).unwrap();
        args["inputs"] = json!({});
        assert_eq!(run(&args).unwrap(), default_eval);
        args["state"]["orient"] = json!({"x":0,"y":0,"z":0,"w":0});
        assert!(run(&args).is_err());
        args["state"]["orient"]["w"] = json!(2);
        assert_eq!(run(&args).unwrap(), default_eval);
        let knot = json!({"altitude": 64, "value": 1, "slope": 0});
        args["atmosphere"] = json!({"knots": [knot, knot]});
        assert!(run(&args).is_err());
    }

    #[test]
    fn dispatches_evaluate_static_and_hover_trim() {
        let eval_res = dispatch(
            "aero_evaluate_static",
            &json!({
                "aircraft": {
                    "mass_elements": l_body_elements_json(),
                    "propellers": [{
                        "pos_plot": [7.0 / 6.0, 100.5 + 1.0 / 3.0, 0.5],
                        "block_axis_plot": [0.0, 1.0, 0.0],
                        "thrust_dir_plot": [0.0, 1.0, 0.0],
                        "max_thrust": 132.0,
                        "inflow_factor": 0.0
                    }]
                },
                "state": { "pos_world": [0.0, 64.0, 0.0] },
                "inputs": { "throttle": 0.5 }
            }),
        )
        .unwrap();
        assert!(eval_res["net_force_world"][1].as_f64().unwrap().abs() < 1e-9);

        let trim_res = dispatch(
            "aero_solve_trim",
            &json!({
                "mode": "hover",
                "aircraft": {
                    "mass_elements": l_body_elements_json(),
                    "propellers": [{
                        "pos_plot": [7.0 / 6.0, 100.5 + 1.0 / 3.0, 0.5],
                        "block_axis_plot": [0.0, 1.0, 0.0],
                        "thrust_dir_plot": [0.0, 1.0, 0.0],
                        "max_thrust": 132.0,
                        "inflow_factor": 0.0
                    }]
                },
                "altitude": 64.0
            }),
        )
        .unwrap();
        assert_eq!(trim_res["converged"], json!(true));
        assert!((trim_res["throttle"].as_f64().unwrap() - 0.5).abs() < 1e-6);
    }

    #[test]
    fn dispatches_cruise_trim_and_simulation_with_cap() {
        let cruise = dispatch(
            "aero_solve_trim",
            &json!({
                "mode": "cruise",
                "aircraft": {
                    "mass_elements": l_body_elements_json(),
                    "sails": [
                        { "pos_plot": [-1.0, 0.0, 0.0], "normal_plot": [0.0, -1.0, 0.0] },
                        { "pos_plot": [1.0, 0.0, 0.0], "normal_plot": [0.0, -1.0, 0.0] },
                        { "pos_plot": [-2.0, 0.0, 0.0], "normal_plot": [0.0, -1.0, 0.0] },
                        { "pos_plot": [2.0, 0.0, 0.0], "normal_plot": [0.0, -1.0, 0.0] },
                        { "pos_plot": [-1.0, 0.0, 4.0], "normal_plot": [0.0, -1.0, 0.0] },
                        { "pos_plot": [1.0, 0.0, 4.0], "normal_plot": [0.0, -1.0, 0.0] }
                    ],
                    "propellers": [{
                        "pos_plot": [0.0, 0.0, -2.0],
                        "block_axis_plot": [0.0, 0.0, -1.0],
                        "thrust_dir_plot": [0.0, 0.0, -1.0],
                        "max_thrust": 300.0,
                        "inflow_factor": 0.02
                    }]
                },
                "altitude": 64.0,
                "forward_speed": 16.0
            }),
        )
        .unwrap();
        assert_eq!(cruise["converged"], json!(true));
        assert_eq!(cruise["statically_stable"], json!(true));

        let sim = dispatch(
            "aero_simulate",
            &json!({
                "aircraft": { "mass_elements": l_body_elements_json() },
                "initial_state": { "pos_world": [0.0, 100.0, 0.0] },
                "sim_config": { "substeps_per_tick": 10, "ticks": 1000, "sample_stride": 200 }
            }),
        )
        .unwrap();
        assert_eq!(sim["substeps_executed"], json!(4000));
        assert_eq!(sim["samples"].as_array().unwrap().len(), 21);
    }

    #[test]
    fn rejects_missing_cruise_speed_and_empty_mass() {
        let missing_speed = dispatch(
            "aero_solve_trim",
            &json!({
                "mode": "cruise",
                "aircraft": { "mass_elements": l_body_elements_json() },
                "altitude": 64.0
            }),
        );
        assert!(missing_speed.is_err());

        let no_mass = dispatch(
            "aero_simulate",
            &json!({ "aircraft": {} }),
        );
        assert!(no_mass.is_err());

        let opt = dispatch(
            "aero_optimize_layout",
            &json!({
                "objective": "cruise_min_throttle",
                "design_space": {
                    "hull_elements": l_body_elements_json(),
                    "altitude": 64.0,
                    "forward_speed": 18.0,
                    "wing_sail_counts": [4, 6, 8],
                    "tail_sail_counts": [1, 2],
                    "tail_z_arms": [3.0, 5.0],
                    "propeller_max_thrusts": [300.0]
                }
            }),
        )
        .unwrap();
        assert!(opt["feasible_count"].as_u64().unwrap() >= 1);
        assert_eq!(opt["candidates"][0]["rank"], json!(1));
    }
}
