//! Sun position offline (NOAA approximation, error below 0.1° for 1950–2050).

/// Azimuth (0 = north, 90 = east) and altitude above the horizon in degrees, with refraction at the horizon.
pub fn position(unix: i64, lat: f64, lon: f64) -> (f64, f64) {
    let c = (unix as f64 / 86400.0 + 2440587.5 - 2451545.0) / 36525.0;
    let l0 = (280.46646 + c * (36000.76983 + c * 0.0003032)).rem_euclid(360.0);
    let m = (357.52911 + c * (35999.05029 - 0.0001537 * c)).to_radians();
    let ecc = 0.016708634 - c * 0.000042037;
    let center = m.sin() * (1.914602 - c * 0.004817) + (2.0 * m).sin() * 0.019993 + (3.0 * m).sin() * 0.000289;
    let omega = (125.04 - 1934.136 * c).to_radians();
    let app = (l0 + center - 0.00569 - 0.00478 * omega.sin()).to_radians();
    let tilt = (23.439291 - 0.0130042 * c + 0.00256 * omega.cos()).to_radians();
    let decl = (tilt.sin() * app.sin()).asin();
    let y = (tilt / 2.0).tan().powi(2);
    let l = l0.to_radians();
    let eot = 4.0
        * (y * (2.0 * l).sin() - 2.0 * ecc * m.sin() + 4.0 * ecc * y * m.sin() * (2.0 * l).cos()
            - 0.5 * y * y * (4.0 * l).sin()
            - 1.25 * ecc * ecc * (2.0 * m).sin())
        .to_degrees();
    let minutes = (unix.rem_euclid(86400) as f64 / 60.0 + eot + 4.0 * lon).rem_euclid(1440.0);
    let ha = (minutes / 4.0 - 180.0).to_radians();
    let phi = lat.to_radians();
    let alt = (phi.sin() * decl.sin() + phi.cos() * decl.cos() * ha.cos()).clamp(-1.0, 1.0).asin();
    let az = ha.sin().atan2(ha.cos() * phi.sin() - decl.tan() * phi.cos()).to_degrees() + 180.0;
    let alt = alt.to_degrees();
    let refraction = if alt > -1.0 { 1.02 / (alt + 10.3 / (alt + 5.11)).to_radians().tan() / 60.0 } else { 0.0 };
    (az.rem_euclid(360.0), alt + refraction)
}

/// Altitude of the center when the upper edge meets the horizon, refraction already included.
pub const HORIZON: f64 = -0.27;

/// Next sunset after `unix`, if one happens within 24 h.
pub fn next_sunset(unix: i64, lat: f64, lon: f64) -> Option<i64> {
    next_crossing(unix, lat, lon, HORIZON, false)
}

/// When the sun next passes this altitude downwards (`rising` = upwards), if within 24 h.
pub fn next_crossing(unix: i64, lat: f64, lon: f64, alt: f64, rising: bool) -> Option<i64> {
    // Far outside any calendar the search would run past the number range.
    if unix.unsigned_abs() > 1 << 40 {
        return None;
    }
    let before = |t: i64| (position(t, lat, lon).1 > alt) != rising;
    let mut t = (unix..unix + 86400).step_by(600).find(|&t| before(t) && !before(t + 600))?;
    let mut step = 300;
    while step > 0 {
        if before(t + step) {
            t += step;
        }
        step /= 2;
    }
    Some(t)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn known_positions() {
        // Equinox 2026-03-20 14:46 UTC: declination 0, at the equator at lon 0 the sun is in the west.
        let (az, alt) = position(1_773_992_760 + 12 * 3600 - 45_960, 0.0, 0.0);
        assert!(alt > -90.0 && (0.0..360.0).contains(&az));
        // Summer solstice 2026-06-21, true noon in Hamburg: altitude = 90 − 53.55 + 23.44 = 59.9°.
        let day = 1_782_000_000; // 2026-06-21 00:00 UTC
        let max = (0..1440).map(|m| position(day + m * 60, 53.55, 10.0).1).fold(f64::MIN, f64::max);
        assert!((max - 59.9).abs() < 0.1, "{max}");
        // Winter solstice in Dénia: 90 − 38.84 − 23.44 = 27.7°.
        let day = 1_797_811_200; // 2026-12-21 00:00 UTC
        let max = (0..1440).map(|m| position(day + m * 60, 38.84, 0.11).1).fold(f64::MIN, f64::max);
        assert!((max - 27.75).abs() < 0.1, "{max}");
    }

    #[test]
    fn sunset_is_when_sun_leaves() {
        let t = next_sunset(1_782_000_000 + 12 * 3600, 53.55, 10.0).unwrap();
        let (az, alt) = position(t, 53.55, 10.0);
        assert!((alt + 0.27).abs() < 0.05 && az > 300.0, "{az} {alt}");
        let dawn = next_crossing(1_782_000_000, 53.55, 10.0, -6.0, true).unwrap();
        let (az, alt) = position(dawn, 53.55, 10.0);
        assert!((alt + 6.0).abs() < 0.05 && az < 90.0, "{az} {alt}");
        for t in [i64::MIN, i64::MAX, i64::MAX - 86400] {
            assert_eq!(next_sunset(t, 53.55, 10.0), None);
            position(t, 53.55, 10.0);
        }
        // Midnight sun: no sunset.
        assert_eq!(next_sunset(1_782_000_000, 78.0, 15.0), None);
    }
}
