//! Clean-room atmospheric density/pressure spline and gravity model.

use serde::{Deserialize, Serialize};

use crate::aero::mass::Vector;

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct PressureKnot {
    pub altitude: f64,
    pub value: f64,
    pub slope: f64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Atmosphere {
    pub gravity_world: Vector,
    pub universal_drag: f64,
    pub knots: Vec<PressureKnot>,
}

impl Default for Atmosphere {
    fn default() -> Self {
        Self::default_overworld()
    }
}

impl Atmosphere {
    /// Default Overworld profile: gravity = (0, -11, 0), universal_drag = 0.09,
    /// sea-level P(64) = 1.0, underground capped <= 1.5, smooth taper to 0.0 at y = 320.
    pub fn default_overworld() -> Self {
        Self {
            gravity_world: [0.0, -11.0, 0.0],
            universal_drag: 0.09,
            knots: vec![
                PressureKnot {
                    altitude: -64.0,
                    value: 1.5,
                    slope: 0.0,
                },
                PressureKnot {
                    altitude: 64.0,
                    value: 1.0,
                    slope: -0.003,
                },
                PressureKnot {
                    altitude: 280.0,
                    value: 0.35,
                    slope: -0.004,
                },
                PressureKnot {
                    altitude: 320.0,
                    value: 0.0,
                    slope: 0.0,
                },
            ],
        }
    }

    pub fn vacuum() -> Self {
        Self {
            gravity_world: [0.0, -11.0, 0.0],
            universal_drag: 0.09,
            knots: vec![PressureKnot {
                altitude: 0.0,
                value: 0.0,
                slope: 0.0,
            }],
        }
    }

    /// Evaluates piecewise cubic Hermite air pressure at world altitude `y`.
    /// Clamped outside knot range and floored at 0.0.
    pub fn pressure_at(&self, y: f64) -> f64 {
        if !y.is_finite() || self.knots.is_empty() {
            return 0.0;
        }
        let first = self.knots[0];
        if y <= first.altitude {
            return first.value.max(0.0);
        }
        let last = self.knots[self.knots.len() - 1];
        if y >= last.altitude {
            return last.value.max(0.0);
        }

        for pair in self.knots.windows(2) {
            let k0 = pair[0];
            let k1 = pair[1];
            if y <= k1.altitude {
                let h = k1.altitude - k0.altitude;
                if h <= 0.0 {
                    return k0.value.max(0.0);
                }
                let t = (y - k0.altitude) / h;
                let t2 = t * t;
                let t3 = t2 * t;
                let h00 = 2.0 * t3 - 3.0 * t2 + 1.0;
                let h10 = t3 - 2.0 * t2 + t;
                let h01 = -2.0 * t3 + 3.0 * t2;
                let h11 = t3 - t2;
                let val = h00 * k0.value + h10 * h * k0.slope + h01 * k1.value + h11 * h * k1.slope;
                return val.max(0.0);
            }
        }
        last.value.max(0.0)
    }

    /// Forward finite-difference pressure gradient along world `+Y`.
    pub fn pressure_gradient_world(&self, y: f64, diff: f64) -> Vector {
        if !y.is_finite() || !diff.is_finite() || diff <= 0.0 {
            return [0.0; 3];
        }
        [0.0, (self.pressure_at(y + diff) - self.pressure_at(y)) / diff, 0.0]
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pressure_clamps_endpoints_and_interpolates_smoothly() {
        let atmo = Atmosphere::default_overworld();
        assert_eq!(atmo.pressure_at(-200.0), 1.5);
        assert_eq!(atmo.pressure_at(-64.0), 1.5);
        assert!((atmo.pressure_at(64.0) - 1.0).abs() < 1e-12);
        assert_eq!(atmo.pressure_at(320.0), 0.0);
        assert_eq!(atmo.pressure_at(500.0), 0.0);

        let mut prev = atmo.pressure_at(-64.0);
        for y in (-63..=320).step_by(5) {
            let cur = atmo.pressure_at(y as f64);
            assert!(cur >= 0.0);
            assert!(cur <= prev + 1e-12);
            prev = cur;
        }
    }

    #[test]
    fn pressure_floor_and_gradient_sign() {
        let dip_atmo = Atmosphere {
            gravity_world: [0.0, -11.0, 0.0],
            universal_drag: 0.09,
            knots: vec![
                PressureKnot {
                    altitude: 0.0,
                    value: 0.05,
                    slope: -0.5,
                },
                PressureKnot {
                    altitude: 10.0,
                    value: 0.05,
                    slope: 0.5,
                },
            ],
        };
        assert_eq!(dip_atmo.pressure_at(5.0), 0.0);

        let atmo = Atmosphere::default_overworld();
        let grad = atmo.pressure_gradient_world(64.0, 0.1);
        assert_eq!(grad[0], 0.0);
        assert!(grad[1] < 0.0);
        assert_eq!(grad[2], 0.0);
        assert_eq!(atmo.pressure_gradient_world(64.0, 0.0), [0.0; 3]);
    }
}
