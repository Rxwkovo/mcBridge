//! Clean-room quaternion, vector, and 3x3 matrix utilities in JOML Plot->World conventions.

use serde::{Deserialize, Serialize};

use crate::aero::mass::{Matrix, Vector};

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct Quat {
    pub x: f64,
    pub y: f64,
    pub z: f64,
    pub w: f64,
}

impl Default for Quat {
    fn default() -> Self {
        Self::identity()
    }
}

impl Quat {
    #[inline]
    pub const fn identity() -> Self {
        Self {
            x: 0.0,
            y: 0.0,
            z: 0.0,
            w: 1.0,
        }
    }

    #[inline]
    pub fn norm_sq(self) -> f64 {
        self.x * self.x + self.y * self.y + self.z * self.z + self.w * self.w
    }

    #[inline]
    pub fn norm(self) -> f64 {
        self.norm_sq().sqrt()
    }

    #[inline]
    pub fn normalized(self) -> Self {
        let n_sq = self.norm_sq();
        if !n_sq.is_finite() || n_sq <= 1e-30 {
            return Self::identity();
        }
        let inv = 1.0 / n_sq.sqrt();
        Self {
            x: self.x * inv,
            y: self.y * inv,
            z: self.z * inv,
            w: self.w * inv,
        }
    }

    #[inline]
    pub const fn conjugate(self) -> Self {
        Self {
            x: -self.x,
            y: -self.y,
            z: -self.z,
            w: self.w,
        }
    }

    #[inline]
    pub fn mul(self, rhs: Self) -> Self {
        Self {
            x: self.w * rhs.x + self.x * rhs.w + self.y * rhs.z - self.z * rhs.y,
            y: self.w * rhs.y - self.x * rhs.z + self.y * rhs.w + self.z * rhs.x,
            z: self.w * rhs.z + self.x * rhs.y - self.y * rhs.x + self.z * rhs.w,
            w: self.w * rhs.w - self.x * rhs.x - self.y * rhs.y - self.z * rhs.z,
        }
    }

    /// Rotates a vector from Plot space into World space (`q * (0, v) * q^-1`).
    #[inline]
    pub fn rotate(self, v: Vector) -> Vector {
        let q = self.normalized();
        let qv = [q.x, q.y, q.z];
        let t = scale(cross(qv, v), 2.0);
        add(v, add(scale(t, q.w), cross(qv, t)))
    }

    /// Rotates a vector from World space into Plot space (`q^-1 * (0, v) * q`).
    #[inline]
    pub fn rotate_inv(self, v: Vector) -> Vector {
        self.conjugate().rotate(v)
    }

    /// Advances orientation using a constant world-space angular velocity over `dt` seconds.
    #[inline]
    pub fn integrate_world_angular(self, omega_world: Vector, dt: f64) -> Self {
        if !dt.is_finite() || dt == 0.0 {
            return self.normalized();
        }
        let omega_norm = norm(omega_world);
        if !omega_norm.is_finite() {
            return self.normalized();
        }
        let theta = omega_norm * dt;
        let delta_q = if theta <= 1e-12 {
            let half_dt = 0.5 * dt;
            Self {
                x: omega_world[0] * half_dt,
                y: omega_world[1] * half_dt,
                z: omega_world[2] * half_dt,
                w: 1.0,
            }
        } else {
            let inv_omega = 1.0 / omega_norm;
            let half_theta = 0.5 * theta;
            let s = half_theta.sin() * inv_omega;
            Self {
                x: omega_world[0] * s,
                y: omega_world[1] * s,
                z: omega_world[2] * s,
                w: half_theta.cos(),
            }
        };
        delta_q.mul(self).normalized()
    }

    /// Constructs orientation as intrinsic YXZ (`q_y(yaw) * q_x(pitch) * q_z(roll)`).
    /// In right-handed `+Y` up / `-Z` forward coordinates, positive `pitch` rotates `-Z` toward `+Y`.
    #[inline]
    pub fn from_euler_yxz(yaw: f64, pitch: f64, roll: f64) -> Self {
        let (sy, cy) = (0.5 * yaw).sin_cos();
        let (sp, cp) = (0.5 * pitch).sin_cos();
        let (sr, cr) = (0.5 * roll).sin_cos();

        let qy = Self {
            x: 0.0,
            y: sy,
            z: 0.0,
            w: cy,
        };
        let qx = Self {
            x: sp,
            y: 0.0,
            z: 0.0,
            w: cp,
        };
        let qz = Self {
            x: 0.0,
            y: 0.0,
            z: sr,
            w: cr,
        };
        qy.mul(qx).mul(qz).normalized()
    }
}

#[inline]
pub fn add(a: Vector, b: Vector) -> Vector {
    [a[0] + b[0], a[1] + b[1], a[2] + b[2]]
}

#[inline]
pub fn sub(a: Vector, b: Vector) -> Vector {
    [a[0] - b[0], a[1] - b[1], a[2] - b[2]]
}

#[inline]
pub fn scale(v: Vector, s: f64) -> Vector {
    [v[0] * s, v[1] * s, v[2] * s]
}

#[inline]
pub fn dot(a: Vector, b: Vector) -> f64 {
    a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}

#[inline]
pub fn cross(a: Vector, b: Vector) -> Vector {
    [
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    ]
}

#[inline]
pub fn norm_sq(v: Vector) -> f64 {
    dot(v, v)
}

#[inline]
pub fn norm(v: Vector) -> f64 {
    norm_sq(v).sqrt()
}

#[inline]
pub fn normalize_or_zero(v: Vector) -> Vector {
    let len_sq = norm_sq(v);
    if !len_sq.is_finite() || len_sq <= 1e-30 {
        [0.0; 3]
    } else {
        scale(v, 1.0 / len_sq.sqrt())
    }
}

#[inline]
pub fn mat_vec(m: Matrix, v: Vector) -> Vector {
    [dot(m[0], v), dot(m[1], v), dot(m[2], v)]
}

#[inline]
pub fn mat_transpose(m: Matrix) -> Matrix {
    [
        [m[0][0], m[1][0], m[2][0]],
        [m[0][1], m[1][1], m[2][1]],
        [m[0][2], m[1][2], m[2][2]],
    ]
}

#[inline]
pub fn mat_mul(a: Matrix, b: Matrix) -> Matrix {
    let mut out = [[0.0; 3]; 3];
    for r in 0..3 {
        for c in 0..3 {
            out[r][c] = a[r][0] * b[0][c] + a[r][1] * b[1][c] + a[r][2] * b[2][c];
        }
    }
    out
}

#[inline]
pub fn quat_to_mat(q: Quat) -> Matrix {
    let q = q.normalized();
    let xx = q.x * q.x;
    let yy = q.y * q.y;
    let zz = q.z * q.z;
    let xy = q.x * q.y;
    let xz = q.x * q.z;
    let yz = q.y * q.z;
    let wx = q.w * q.x;
    let wy = q.w * q.y;
    let wz = q.w * q.z;

    [
        [1.0 - 2.0 * (yy + zz), 2.0 * (xy - wz), 2.0 * (xz + wy)],
        [2.0 * (xy + wz), 1.0 - 2.0 * (xx + zz), 2.0 * (yz - wx)],
        [2.0 * (xz - wy), 2.0 * (yz + wx), 1.0 - 2.0 * (xx + yy)],
    ]
}

#[inline]
pub fn rotate_tensor_to_world(q: Quat, tensor_plot: Matrix) -> Matrix {
    let r = quat_to_mat(q);
    mat_mul(mat_mul(r, tensor_plot), mat_transpose(r))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::f64::consts::{FRAC_PI_2, FRAC_PI_6};

    #[test]
    fn quat_rotate_roundtrip_and_matrix_agreement() {
        let q = Quat::from_euler_yxz(0.4, -0.25, 0.7);
        let v = [1.5, -2.25, 3.75];

        let rotated = q.rotate(v);
        let roundtrip = q.rotate_inv(rotated);
        for axis in 0..3 {
            assert!((roundtrip[axis] - v[axis]).abs() < 1e-12);
        }

        let by_mat = mat_vec(quat_to_mat(q), v);
        for axis in 0..3 {
            assert!((rotated[axis] - by_mat[axis]).abs() < 1e-12);
        }

        let id = Quat::identity();
        assert_eq!(id.rotate(v), v);
        let prod = q.mul(q.conjugate()).normalized();
        assert!(prod.x.abs() < 1e-12);
        assert!(prod.y.abs() < 1e-12);
        assert!(prod.z.abs() < 1e-12);
        assert!((prod.w - 1.0).abs() < 1e-12);
    }

    #[test]
    fn euler_yxz_positive_pitch_rotates_forward_nose_up() {
        let q = Quat::from_euler_yxz(0.0, FRAC_PI_6, 0.0);
        let forward_world = q.rotate([0.0, 0.0, -1.0]);
        assert!(forward_world[0].abs() < 1e-12);
        assert!((forward_world[1] - 0.5).abs() < 1e-12);
        assert!((forward_world[2] + (3.0_f64).sqrt() * 0.5).abs() < 1e-12);
    }

    #[test]
    fn angular_integration_preserves_unit_norm_and_direction() {
        let mut q = Quat::identity();
        let omega = [0.0, 0.0, FRAC_PI_2];
        for _ in 0..40 {
            q = q.integrate_world_angular(omega, 0.025);
            assert!((q.norm() - 1.0).abs() < 1e-12);
        }
        // After 1.0 s at pi/2 rad/s around +Z, +X rotates to +Y.
        let rotated = q.rotate([1.0, 0.0, 0.0]);
        assert!(rotated[0].abs() < 1e-12);
        assert!((rotated[1] - 1.0).abs() < 1e-12);
        assert!(rotated[2].abs() < 1e-12);
    }
}
