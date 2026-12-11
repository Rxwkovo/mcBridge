//! Plot-space mass properties for resolved components. Positions are in blocks and masses in kpg.
//! The catalog resolves each block's properties and transforms attached parts into the parent plot.

use serde::{Deserialize, Serialize};

pub type Vector = [f64; 3];
pub type Matrix = [[f64; 3]; 3];

#[derive(Debug, Clone, Copy, Serialize, Deserialize)]
pub struct MassElement {
    pub mass: f64,
    pub center_plot: Vector,
    /// Row-major tensor about this element's center, expressed in the parent plot axes.
    pub inertia_at_center_plot: Matrix,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize)]
pub struct MassProperties {
    pub mass: f64,
    pub center_plot: Vector,
    pub inertia_plot: Matrix,
    pub inverse_inertia_plot: Matrix,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum MassError {
    InvalidElement,
    NoMass,
    InvalidAggregate,
}

pub fn aggregate(elements: &[MassElement]) -> Result<MassProperties, MassError> {
    let mut mass = 0.0;
    let mut origin = [0.0; 3];
    let mut moment = [0.0; 3];
    for part in elements {
        if !part.mass.is_finite() || part.mass < 0.0 {
            return Err(MassError::InvalidElement);
        }
        if part.mass == 0.0 {
            continue;
        }
        if !part
            .center_plot
            .iter()
            .all(|component| component.is_finite())
            || !is_symmetric_finite(part.inertia_at_center_plot)
        {
            return Err(MassError::InvalidElement);
        }
        if mass == 0.0 {
            origin = part.center_plot;
        }
        mass += part.mass;
        for axis in 0..3 {
            moment[axis] += part.mass * (part.center_plot[axis] - origin[axis]);
        }
    }
    if mass == 0.0 {
        return Err(MassError::NoMass);
    }

    let relative_center = moment.map(|component| component / mass);
    let center_plot = std::array::from_fn(|axis| origin[axis] + relative_center[axis]);
    let mut inertia_plot = [[0.0; 3]; 3];
    for part in elements.iter().filter(|part| part.mass > 0.0) {
        let offset: Vector = std::array::from_fn(|axis| {
            (part.center_plot[axis] - origin[axis]) - relative_center[axis]
        });
        for row in 0..3 {
            for column in row..3 {
                let shift = if row == column {
                    let a = offset[(row + 1) % 3];
                    let b = offset[(row + 2) % 3];
                    a * a + b * b
                } else {
                    -offset[row] * offset[column]
                };
                let intrinsic = part.inertia_at_center_plot[row][column];
                inertia_plot[row][column] += intrinsic + part.mass * shift;
                inertia_plot[column][row] = inertia_plot[row][column];
            }
        }
    }

    if !mass.is_finite() || !center_plot.iter().all(|component| component.is_finite()) {
        return Err(MassError::InvalidAggregate);
    }
    let inverse_inertia_plot = invert_positive_definite(inertia_plot)?;
    Ok(MassProperties {
        mass,
        center_plot,
        inertia_plot,
        inverse_inertia_plot,
    })
}

fn is_symmetric_finite(matrix: Matrix) -> bool {
    matrix.iter().flatten().all(|value| value.is_finite())
        && [(0, 1), (0, 2), (1, 2)].into_iter().all(|(row, column)| {
            let a = matrix[row][column];
            let b = matrix[column][row];
            (a - b).abs() <= 1e-12 * a.abs().max(b.abs())
        })
}

fn invert_positive_definite(matrix: Matrix) -> Result<Matrix, MassError> {
    // Factor the symmetric tensor as L Lᵀ, then solve against the three unit vectors.
    let mut lower = [[0.0_f64; 3]; 3];
    for row in 0..3 {
        for column in 0..=row {
            let residual = matrix[row][column]
                - (0..column)
                    .map(|axis| lower[row][axis] * lower[column][axis])
                    .sum::<f64>();
            lower[row][column] = if row == column {
                if !residual.is_finite() || residual <= 0.0 {
                    return Err(MassError::InvalidAggregate);
                }
                residual.sqrt()
            } else {
                residual / lower[column][column]
            };
        }
    }

    let mut inverse = [[0.0; 3]; 3];
    for column in 0..3 {
        let mut forward = [0.0; 3];
        for row in 0..3 {
            let rhs = if row == column { 1.0 } else { 0.0 };
            let known = (0..row)
                .map(|axis| lower[row][axis] * forward[axis])
                .sum::<f64>();
            forward[row] = (rhs - known) / lower[row][row];
        }
        for row in (0..3).rev() {
            let known = ((row + 1)..3)
                .map(|axis| lower[axis][row] * inverse[axis][column])
                .sum::<f64>();
            inverse[row][column] = (forward[row] - known) / lower[row][row];
        }
    }
    if !inverse.iter().flatten().all(|value| value.is_finite()) {
        return Err(MassError::InvalidAggregate);
    }
    Ok(inverse)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matches_native_asymmetric_impulse_fixture() {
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
        let properties = aggregate(&parts).unwrap();
        assert_eq!(properties.mass, 6.0);
        let expected_center = [7.0 / 6.0, 100.5 + 1.0 / 3.0, 0.5];
        for (actual, expected) in properties.center_plot.into_iter().zip(expected_center) {
            assert!((actual - expected).abs() < 1e-12);
        }

        // Columns are measured world angular deltas from 2 kpg·m²/s plot impulses
        // on the unrotated native body in scripts/v12-aero/verify-native-impulse.mjs.
        let native = [
            [0.9333333373, 0.2666667104, 7.663e-9],
            [0.2666667104, 0.9333335757, -7.663e-9],
            [0.0, 0.0, 0.5454545617],
        ];
        for (axis, values) in native.into_iter().enumerate() {
            for (component, measured) in values.into_iter().enumerate() {
                let predicted = 2.0 * properties.inverse_inertia_plot[component][axis];
                assert!((measured - predicted).abs() < 1e-5);
            }
        }
    }

    #[test]
    fn rejects_non_finite_or_singular_mass_properties() {
        let mut component = MassElement {
            mass: 2.0,
            center_plot: [0.0; 3],
            inertia_at_center_plot: [[0.0; 3]; 3],
        };
        assert_eq!(aggregate(&[]).unwrap_err(), MassError::NoMass);
        assert_eq!(
            aggregate(&[component]).unwrap_err(),
            MassError::InvalidAggregate
        );
        component.center_plot[0] = f64::NAN;
        assert_eq!(
            aggregate(&[component]).unwrap_err(),
            MassError::InvalidElement
        );
    }
}
