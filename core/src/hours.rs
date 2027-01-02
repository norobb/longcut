//! `opening_hours` from OSM, evaluated offline. The common forms are understood; everything else
//! gives "unknown", never a guess.
//!
//! Times are local: Unix seconds plus the offset from the request, from here on in minutes since 1970.

use crate::api::{LatLon, Open};
use crate::sun;

const DAY: i64 = 1440;

#[derive(Default, Debug)]
struct Rule {
    /// Periods as month·100 + day, empty = the whole year.
    dates: Vec<(u16, u16)>,
    /// Single days are named: also applies on public holidays.
    dated: bool,
    /// Bit 0 = Monday.
    days: u8,
    holiday: bool,
    /// Minutes after midnight, end up to 48:00; empty = closed. `true` = maybe open, the end is not known.
    spans: Vec<(u16, u16, bool)>,
    /// Appended with a comma: adds instead of replacing.
    add: bool,
}

#[derive(Clone, Copy, PartialEq, Debug)]
enum Tok {
    Month(u16),
    Day(u8),
    Holiday,
    Num(u16),
    Time(u16),
    Dash,
    Comma,
    Semi,
    Colon,
    Plus,
    Off,
    Always,
}

fn lex(s: &str) -> Option<Vec<Tok>> {
    let s = s.replace(['–', '—'], "-").to_ascii_lowercase();
    let b = s.as_bytes();
    let (mut i, mut out) = (0, vec![]);
    let digits = |from: usize| from + b[from..].iter().take_while(|c| c.is_ascii_digit()).count();
    while i < b.len() {
        let c = b[i];
        if c.is_ascii_digit() {
            let j = digits(i);
            let n: u16 = s[i..j].parse().ok()?;
            if s[i..].starts_with("24/7") {
                out.push(Tok::Always);
                i += 4;
            } else if b.get(j) == Some(&b':') && b.get(j + 1).is_some_and(u8::is_ascii_digit) {
                let k = digits(j + 1);
                let m: u16 = s[j + 1..k].parse().ok()?;
                if j - i > 2 || k - j != 3 || m > 59 || n > 48 || n * 60 + m > 48 * 60 {
                    return None;
                }
                out.push(Tok::Time(n * 60 + m));
                i = k;
            } else {
                // Year numbers and anything above 31 we do not understand.
                if n == 0 || n > 31 {
                    return None;
                }
                out.push(Tok::Num(n));
                i = j;
            }
        } else if c.is_ascii_alphabetic() {
            let j = i + b[i..].iter().take_while(|c| c.is_ascii_alphabetic()).count();
            const DAYS: [&str; 7] = ["mo", "tu", "we", "th", "fr", "sa", "su"];
            const MONTHS: [&str; 12] = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"];
            let w = &s[i..j];
            out.push(if let Some(d) = DAYS.iter().position(|d| *d == w) {
                Tok::Day(d as u8)
            } else if let Some(m) = MONTHS.iter().position(|m| *m == w) {
                Tok::Month(m as u16 + 1)
            } else {
                match w {
                    "ph" => Tok::Holiday,
                    "off" | "closed" => Tok::Off,
                    _ => return None,
                }
            });
            i = j;
        } else {
            match c {
                b' ' => {}
                b'-' => out.push(Tok::Dash),
                b',' => out.push(Tok::Comma),
                b';' => out.push(Tok::Semi),
                b':' => out.push(Tok::Colon),
                b'+' => out.push(Tok::Plus),
                _ => return None,
            }
            i += 1;
        }
    }
    Some(out)
}

fn parse(spec: &str) -> Option<Vec<Rule>> {
    let t = lex(spec)?;
    let at = |i: usize| t.get(i).copied();
    let (mut i, mut add, mut rules) = (0, false, vec![]);
    while i < t.len() {
        let mut r = Rule { add, ..Rule::default() };
        // "Jun 15-Sep 15", "Apr-Oct", "Dec 24-31", "Jan 01,Dec 25"
        while let Some(Tok::Month(m)) = at(i) {
            i += 1;
            let mut range = (m * 100 + 1, m * 100 + 31);
            if let Some(Tok::Num(d)) = at(i) {
                range = (m * 100 + d, m * 100 + d);
                r.dated = true;
                i += 1;
            }
            if at(i) == Some(Tok::Dash) {
                i += 1;
                match (at(i)?, at(i + 1)) {
                    (Tok::Month(n), Some(Tok::Num(d))) => (range.1, i) = (n * 100 + d, i + 2),
                    (Tok::Month(n), _) => (range.1, i) = (n * 100 + 31, i + 1),
                    (Tok::Num(d), _) => (range.1, i) = (m * 100 + d, i + 1),
                    _ => return None,
                }
            }
            r.dates.push(range);
            if at(i) == Some(Tok::Comma) && matches!(at(i + 1), Some(Tok::Month(_))) {
                i += 1;
            }
        }
        if !r.dates.is_empty() && at(i) == Some(Tok::Colon) {
            i += 1;
        }
        loop {
            match at(i) {
                Some(Tok::Day(a)) => {
                    let mut b = a;
                    i += 1;
                    if at(i) == Some(Tok::Dash) {
                        let Some(Tok::Day(d)) = at(i + 1) else { return None };
                        (b, i) = (d, i + 2);
                    }
                    let mut d = a;
                    loop {
                        r.days |= 1 << d;
                        if d == b {
                            break;
                        }
                        d = (d + 1) % 7;
                    }
                }
                Some(Tok::Holiday) => (r.holiday, i) = (true, i + 1),
                _ => break,
            }
            if at(i) == Some(Tok::Comma) && matches!(at(i + 1), Some(Tok::Day(_) | Tok::Holiday)) {
                i += 1;
            }
        }
        let every_day = r.days == 0 && !r.holiday;
        match at(i) {
            Some(Tok::Off) => i += 1,
            Some(Tok::Always) => {
                (r.holiday, i) = (true, i + 1);
                r.spans.push((0, DAY as u16, false));
            }
            Some(Tok::Time(_)) => loop {
                let Some(Tok::Time(a)) = at(i) else { return None };
                // "11:00+" and "17:00-23:00+": how long it stays open is not said.
                let (end, open_end) = if at(i + 1) == Some(Tok::Plus) {
                    i += 2;
                    (a, true)
                } else {
                    let (Some(Tok::Dash), Some(Tok::Time(b))) = (at(i + 1), at(i + 2)) else { return None };
                    let plus = at(i + 3) == Some(Tok::Plus);
                    i += 3 + usize::from(plus);
                    (if b > a { b } else { b + DAY as u16 }, plus)
                };
                if a >= DAY as u16 || end - a > DAY as u16 {
                    return None;
                }
                if end > a {
                    r.spans.push((a, end, false));
                }
                if open_end {
                    // Unknown until 05:00 the next morning, and at least for five hours.
                    r.spans.push((end, (end + 5 * 60).max(DAY as u16 + 5 * 60), true));
                }
                if at(i) == Some(Tok::Comma) && matches!(at(i + 1), Some(Tok::Time(_))) {
                    i += 1;
                } else {
                    break;
                }
            },
            _ => return None,
        }
        if every_day {
            r.days = 0x7f;
        }
        rules.push(r);
        match at(i) {
            None => break,
            Some(Tok::Semi) => add = false,
            Some(Tok::Comma) => add = true,
            _ => return None,
        }
        i += 1;
    }
    (!rules.is_empty()).then_some(rules)
}

/// Days since 1970 → (year, month, day), proleptic Gregorian.
fn civil(z: i64) -> (i64, u16, u16) {
    let z = z + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let day = (doy - (153 * mp + 2) / 5 + 1) as u16;
    let month = if mp < 10 { mp + 3 } else { mp - 9 } as u16;
    (yoe + era * 400 + i64::from(month <= 2), month, day)
}

/// Easter Sunday as month and day (Gregorian).
fn easter(y: i64) -> (u16, u16) {
    let (a, b, c) = (y % 19, y / 100, y % 100);
    let h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30;
    let l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7;
    let n = h + l - 7 * ((a + 11 * h + 22 * l) / 451) + 114;
    ((n / 31) as u16, (n % 31 + 1) as u16)
}

/// Days since 1970, the inverse of `civil`.
fn days(y: i64, m: u16, d: u16) -> i64 {
    let y = y - i64::from(m <= 2);
    let (era, yoe) = (y.div_euclid(400), y.rem_euclid(400));
    let doy = (153 * i64::from((m + 9) % 12) + 2) / 5 + i64::from(d) - 1;
    era * 146_097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719_468
}

/// Countries with a calendar below. Turkey has lunar holidays and stays out.
const CALENDARS: [&str; 10] = ["CZ", "DE", "ES", "FR", "GB", "IT", "NL", "PL", "PT", "US"];

/// Is `day` a public holiday at `at`? `None` = only in parts of the country or not every year, and the place does
/// not tell. Regions are rough boxes that lie inside them.
///
/// Sources, read 2027-01-01: BOE-A-2026-21254 (Spain 2027), gov.uk/bank-holidays, opm.gov (US federal), the
/// Wikipedia lists "Public holidays in …" for the others.
///
/// shortcut: town festivals are missing (Madrid, Barcelona, Lisbon, Augsburg, Italian patron saints), and Brandenburg's
/// Easter and Whit Sunday; more only with a holiday list per region in the package.
fn holiday(day: i64, country: &str, at: LatLon) -> Option<bool> {
    let (y, m, d) = civil(day);
    let md = (m, d);
    let (em, ed) = easter(y);
    let since = day - days(y, em, ed);
    // 0 = Monday.
    let weekday = (day + 3).rem_euclid(7);
    let (mon, tue) = (weekday == 0, weekday == 1);
    let inside = |s: f64, w: f64, n: f64, e: f64| (s..=n).contains(&at[0]) && (w..=e).contains(&at[1]);
    // Certainly one, or possibly one.
    let (yes, maybe) = match country {
        "DE" => {
            // Schleswig-Holstein, Hamburg, Bremen and the north of Lower Saxony: 31 October and no other state day.
            let north = inside(53.0, 8.0, 54.9, 10.55);
            let state = matches!(md, (1, 6) | (3, 8) | (8, 15) | (9, 20) | (10, 31) | (11, 1))
                || since == 60
                // Day of Repentance and Prayer (Saxony): the Wednesday before 23 November.
                || m == 11 && weekday == 2 && (16..=22).contains(&d)
                // Berlin, once.
                || (y, m, d) == (2028, 6, 17);
            let all = matches!(md, (1, 1) | (5, 1) | (10, 3) | (12, 25) | (12, 26)) || matches!(since, -2 | 1 | 39 | 50);
            (all || north && md == (10, 31), !north && state)
        }
        "ES" => {
            let national = |md| matches!(md, (1, 1) | (1, 6) | (5, 1) | (8, 15) | (10, 12) | (11, 1) | (12, 6) | (12, 8) | (12, 25));
            // A national day on a Sunday is moved to Monday by some communities in some years.
            let moved = mon && {
                let (_, m, d) = civil(day - 1);
                national((m, d))
            };
            let (own, some) = if inside(40.75, 0.8, 42.4, 3.35) {
                // Catalonia
                (since == 1 || matches!(md, (6, 24) | (9, 11) | (12, 26)), false)
            } else if inside(38.0, -0.85, 39.8, 0.6) || inside(39.8, -0.4, 40.5, 0.6) {
                // Valencian Community
                (since == 1 || matches!(md, (3, 19) | (10, 9)), md == (6, 24))
            } else if inside(40.15, -3.95, 40.8, -3.33) {
                // Community of Madrid
                (since == -3 || md == (5, 2), matches!(md, (3, 19) | (7, 25)))
            } else {
                let any = matches!(md, (2, 28) | (3, 1) | (3, 19) | (4, 23) | (5, 2) | (5, 17) | (5, 30) | (5, 31) | (6, 9)
                    | (6, 13) | (6, 24) | (7, 25) | (7, 28) | (8, 5) | (9, 2) | (9, 8) | (9, 11) | (9, 15) | (10, 7) | (10, 9)
                    | (10, 11) | (12, 3) | (12, 26));
                (false, any || matches!(since, -3 | 1 | 60))
            };
            (national(md) || since == -2 || own, some || moved)
        }
        "FR" => {
            let overseas = !inside(41.0, -5.5, 51.2, 9.8);
            // Good Friday and 26 December: Alsace, Moselle and some overseas.
            let alsace = (overseas || inside(47.4, 5.9, 49.6, 8.3)) && (since == -2 || md == (12, 26));
            let abolition = overseas && (since == -24 || matches!(md, (4, 27) | (5, 22) | (5, 27) | (5, 28) | (6, 10) | (10, 9) | (12, 20)));
            let all = matches!(md, (1, 1) | (5, 1) | (5, 8) | (7, 14) | (8, 15) | (11, 1) | (11, 11) | (12, 25)) || matches!(since, 1 | 39 | 50);
            (all, alsace || abolition)
        }
        "IT" => {
            let all = matches!(md, (1, 1) | (1, 6) | (4, 25) | (5, 1) | (6, 2) | (8, 15) | (11, 1) | (12, 8) | (12, 25) | (12, 26));
            // South Tyrol has Whit Monday.
            (all || since == 1 || y >= 2026 && md == (10, 4), since == 50 && inside(46.2, 10.35, 47.1, 12.5))
        }
        "NL" => {
            // King's Day moves to Saturday when the 27th is a Sunday.
            let king = md == (4, 27) && weekday != 6 || md == (4, 26) && weekday == 5;
            (king || matches!(md, (1, 1) | (12, 25) | (12, 26)) || matches!(since, 0 | 1 | 39 | 49 | 50), since == -2 || md == (5, 5))
        }
        "PT" => {
            let all = matches!(md, (1, 1) | (4, 25) | (5, 1) | (6, 10) | (8, 15) | (10, 5) | (11, 1) | (12, 1) | (12, 8) | (12, 25));
            // Carnival is optional; Madeira and the Azores have days of their own.
            let islands = at[1] < -12.0 && (matches!(md, (4, 2) | (7, 1) | (12, 26)) || since == 50);
            (all || matches!(since, -2 | 0 | 60), since == -47 || islands)
        }
        "PL" => {
            let all = matches!(md, (1, 1) | (1, 6) | (5, 1) | (5, 3) | (8, 15) | (11, 1) | (11, 11) | (12, 25) | (12, 26));
            (all || y >= 2025 && md == (12, 24) || matches!(since, 0 | 1 | 49 | 60), false)
        }
        "CZ" => {
            let all = matches!(md, (1, 1) | (5, 1) | (5, 8) | (7, 5) | (7, 6) | (9, 28) | (10, 28) | (11, 17) | (12, 24) | (12, 25) | (12, 26));
            (all || matches!(since, -2 | 1), false)
        }
        "GB" => {
            let all = matches!(md, (1, 1) | (12, 25) | (12, 26)) || since == -2 || mon && m == 5 && (d <= 7 || d >= 25);
            // The days of only Scotland, England, Wales or Northern Ireland, and the substitutes for weekends.
            let some = matches!(md, (1, 2) | (3, 17) | (7, 12) | (11, 30))
                || since == 1
                || mon && m == 8 && (d <= 7 || d >= 25)
                || (mon || tue) && matches!(md, (12, 27) | (12, 28) | (1, 3) | (1, 4))
                || mon && matches!(md, (12, 1) | (12, 2) | (3, 18) | (3, 19) | (7, 13) | (7, 14));
            (all, some)
        }
        "US" => {
            let thanksgiving = m == 11 && weekday == 3 && (22..=28).contains(&d);
            let all = matches!(md, (1, 1) | (7, 4) | (12, 25)) || mon && (m == 5 && d >= 25 || m == 9 && d <= 7) || thanksgiving;
            // Federal or state days on which many shops open as usual, and the day off for a weekend holiday.
            let fixed = |md| matches!(md, (1, 1) | (6, 19) | (7, 4) | (11, 11) | (12, 25));
            let observed = weekday == 4 && { let (_, m, d) = civil(day + 1); fixed((m, d)) } || mon && { let (_, m, d) = civil(day - 1); fixed((m, d)) };
            let some = fixed(md)
                || observed
                || matches!(md, (2, 12) | (3, 31))
                || since == -2
                || mon && (matches!(m, 1 | 2) && (15..=21).contains(&d) || m == 10 && (8..=14).contains(&d))
                // Election Day and the Friday after Thanksgiving.
                || tue && m == 11 && (2..=8).contains(&d)
                || weekday == 4 && m == 11 && (23..=29).contains(&d);
            (all, some)
        }
        _ => (matches!(md, (1, 1) | (12, 25)), false),
    };
    if yes { Some(true) } else if maybe { None } else { Some(false) }
}

/// Opening intervals of one day in minutes since 1970, `true` = maybe open; `None` = unknown.
fn day(rules: &[Rule], day: i64, country: &str, at: LatLon) -> Option<Vec<(i64, i64, bool)>> {
    // Without a holiday calendar a holiday rule cannot be applied, unless it says the same for every day.
    if !CALENDARS.contains(&country) && rules.iter().any(|r| r.holiday && r.days != 0x7f && r.spans != [(0, DAY as u16, false)]) {
        return None;
    }
    match holiday(day, country, at) {
        Some(special) => hours_of(rules, day, special),
        // Maybe a holiday: hours that mention holidays are known only as far as both readings agree.
        None if rules.iter().any(|r| r.holiday) => hours_of(rules, day, true).filter(|h| hours_of(rules, day, false).as_ref() == Some(h)),
        // Others are read as on any day, or a single state's holiday would blank every shop and open every park gate.
        None => hours_of(rules, day, false),
    }
}

/// The intervals of one day, which is a public holiday (`special`) or not.
fn hours_of(rules: &[Rule], day: i64, special: bool) -> Option<Vec<(i64, i64, bool)>> {
    let (_, m, d) = civil(day);
    let md = m * 100 + d;
    let weekday = (day + 3).rem_euclid(7);
    let mut out: Vec<(u16, u16, bool)> = vec![];
    let mut applied = false;
    for r in rules {
        let in_range = |&(a, b): &(u16, u16)| if a <= b { (a..=b).contains(&md) } else { md >= a || md <= b };
        if !r.dates.is_empty() && !r.dates.iter().any(in_range) {
            continue;
        }
        // On holidays only what explicitly means them counts.
        let on_weekday = r.days & (1 << weekday) != 0;
        let fits = if special { r.holiday || r.dated && on_weekday } else { on_weekday };
        if !fits {
            continue;
        }
        applied = true;
        if !r.add || r.spans.is_empty() {
            out.clear();
        }
        out.extend(&r.spans);
    }
    if special && !applied {
        return None;
    }
    let base = day * DAY;
    Some(out.iter().map(|&(a, b, maybe)| (base + i64::from(a), base + i64::from(b), maybe)).collect())
}

/// Word, altitude of the sun, rising.
const SUN: [(&str, f64, bool); 4] = [("sunrise", sun::HORIZON, true), ("sunset", sun::HORIZON, false), ("dawn", -6.0, true), ("dusk", -6.0, false)];

/// Rules with the sun's words as clock times of this day.
fn by_sun(spec: &str, day: i64, tz_s: i32, at: LatLon) -> Option<Vec<Rule>> {
    let mut s = spec.to_string();
    for (word, alt, rising) in SUN.iter().filter(|w| spec.contains(w.0)) {
        let midnight = day.saturating_mul(86400).saturating_sub(i64::from(tz_s));
        // Evenings from noon on: a route asks this for every gate around.
        let from = if *rising { midnight } else { midnight.saturating_add(43200) };
        let m = (sun::next_crossing(from, at[0], at[1], *alt, *rising)? - midnight) / 60;
        s = s.replace(word, &format!("{:02}:{:02}", m / 60, m % 60));
    }
    parse(&s)
}

/// State at time `unix` and next change as local time `YYYY-MM-DDThh:mm`; `at` is only needed for sunrise and sunset.
pub fn status(spec: &str, unix: i64, tz_s: i32, country: &str, at: LatLon) -> (Open, Option<String>) {
    look(spec, unix, tz_s, country, at, 8)
}

/// Certainly closed? Cheaper than `status`: only today and last night matter.
pub fn closed(spec: &str, unix: i64, tz_s: i32, country: &str, at: LatLon) -> bool {
    look(spec, unix, tz_s, country, at, 0).0 == Open::Closed
}

fn look(spec: &str, unix: i64, tz_s: i32, country: &str, at: LatLon, ahead: i64) -> (Open, Option<String>) {
    const UNKNOWN: (Open, Option<String>) = (Open::Unknown, None);
    let spec = spec.to_ascii_lowercase();
    let sunny = SUN.iter().any(|w| spec.contains(w.0));
    let fixed = if sunny { None } else { parse(&spec) };
    if fixed.is_none() && !sunny {
        return UNKNOWN;
    }
    let now = unix.saturating_add(i64::from(tz_s)).div_euclid(60);
    let today = now.div_euclid(DAY);
    // Yesterday because of the nights, the days ahead for the next change.
    let days: Vec<_> = (today - 1..=today + ahead).map(|d| match &fixed {
        Some(rules) => day(rules, d, country, at),
        None => day(&by_sun(&spec, d, tz_s, at)?, d, country, at),
    }).collect();
    let (maybe, sure): (Vec<_>, Vec<_>) = days.iter().flatten().flatten().copied().partition(|s| s.2);
    let mut spans: Vec<(i64, i64)> = sure.iter().map(|s| (s.0, s.1)).collect();
    spans.sort_unstable();
    let mut merged: Vec<(i64, i64)> = vec![];
    for (a, b) in spans {
        match merged.last_mut() {
            Some(l) if a <= l.1 => l.1 = l.1.max(b),
            _ => merged.push((a, b)),
        }
    }
    let open = merged.iter().find(|s| s.0 <= now && now < s.1);
    // If today is unknown, only a night from yesterday counts; if yesterday is unknown, the
    // early hours are open as long as today says nothing.
    let unsure = |t: i64| maybe.iter().any(|s| s.0 <= t && t < s.1);
    if open.is_none() && (unsure(now) || days[1].is_none() || days[0].is_none() && now - today * DAY < 6 * 60) {
        return UNKNOWN;
    }
    let change = match open {
        // Closing time is no news if it may stay open after it.
        Some(s) => Some(s.1).filter(|end| *end < (today + ahead) * DAY && !unsure(*end)),
        None => merged.iter().map(|s| s.0).chain(maybe.iter().map(|s| s.0)).filter(|start| *start > now).min(),
    };
    // An unknown day in between (or right at the change) makes the time worthless.
    let change = change.filter(|c| (today + 1..=c.div_euclid(DAY)).all(|d| days[(d - today + 1) as usize].is_some()));
    let text = change.map(|c| {
        let (y, m, d) = civil(c.div_euclid(DAY));
        let t = c.rem_euclid(DAY);
        format!("{y:04}-{m:02}-{d:02}T{:02}:{:02}", t / 60, t % 60)
    });
    (if open.is_some() { Open::Open } else { Open::Closed }, text)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Local time as Unix seconds at offset 0.
    fn at(y: i64, m: u16, d: u16, h: i64, min: i64) -> i64 {
        let day = (-1000..40_000).find(|z| civil(*z) == (y, m, d)).unwrap();
        day * 86400 + h * 3600 + min * 60
    }

    fn check(spec: &str, t: i64, open: Open, next: &str) {
        let got = status(spec, t, 0, "DE", HAMBURG);
        assert_eq!((got.0, got.1.as_deref().unwrap_or("")), (open, next), "{spec} @ {:?}", civil(t / 86400));
        assert_eq!(closed(spec, t, 0, "DE", HAMBURG), open == C, "{spec} @ {:?}", civil(t / 86400));
    }

    use Open::{Closed as C, Open as O, Unknown as U};
    const HAMBURG: LatLon = [53.55, 10.0];

    #[test]
    fn calendar() {
        assert_eq!(civil(0), (1970, 1, 1));
        assert_eq!(civil(20_812), (2026, 12, 25));
        assert_eq!((easter(2026), easter(2027), easter(2038)), ((4, 5), (3, 28), (4, 25)));
        // Good Friday, Easter Monday, Ascension 2026.
        for (m, d) in [(4, 3), (4, 6), (5, 14), (5, 25)] {
            assert_eq!(holiday(at(2026, m, d, 0, 0) / 86400, "DE", HAMBURG), Some(true), "{m}-{d}");
        }
        assert_eq!(holiday(at(2026, 4, 2, 0, 0) / 86400, "DE", HAMBURG), Some(false));
        assert_eq!(holiday(at(2026, 5, 14, 0, 0) / 86400, "ES", HAMBURG), Some(false));
        assert!((-1000..40_000).step_by(7).all(|z| { let (y, m, d) = civil(z); days(y, m, d) == z }));
    }

    #[test]
    fn common_forms() {
        // 2026-12-21 is a Monday.
        let mo = |h, m| at(2026, 12, 14, h, m);
        let week = "Mo-Fr 09:00-18:00";
        check(week, mo(8, 59), C, "2026-12-14T09:00");
        check(week, mo(9, 0), O, "2026-12-14T18:00");
        check(week, mo(18, 0), C, "2026-12-15T09:00");
        check(week, at(2026, 12, 19, 12, 0), C, "2026-12-21T09:00");
        let lunch = "Mo-Fr 09:00-13:00,16:00-20:00; Sa 10:00-14:00; Su off";
        check(lunch, mo(14, 0), C, "2026-12-14T16:00");
        check(lunch, at(2026, 12, 19, 11, 0), O, "2026-12-19T14:00");
        check("Mo-Fr 9:00 - 18:00, Sa 10:00-14:00", at(2026, 12, 19, 11, 0), O, "2026-12-19T14:00");
        check("Mo,We,Fr 09:00-12:00", at(2026, 12, 15, 10, 0), C, "2026-12-16T09:00");
        check("10:00-22:00", at(2026, 12, 20, 21, 0), O, "2026-12-20T22:00");
        check("24/7", mo(3, 0), O, "");
        check("Mo-Su 00:00-24:00", mo(3, 0), O, "");
        check("Mo-Su off", mo(3, 0), C, "");
    }

    #[test]
    fn past_midnight() {
        let bar = "Fr,Sa 18:00-02:00";
        check(bar, at(2026, 12, 19, 1, 0), O, "2026-12-19T02:00");
        check(bar, at(2026, 12, 20, 1, 0), O, "2026-12-20T02:00");
        check(bar, at(2026, 12, 20, 3, 0), C, "");
        check("Mo-Su 18:00-26:00", at(2026, 12, 15, 1, 30), O, "2026-12-15T02:00");
        // A closing day afterwards leaves yesterday's night standing.
        check("Mo-Su 20:00-03:00; Tu off", at(2026, 12, 15, 1, 0), O, "2026-12-15T03:00");
    }

    /// "+": certainly open as far as it says, then unknown until the morning, never guessed.
    #[test]
    fn open_end() {
        // 2026-12-14 is a Monday.
        let mo = |h, m| at(2026, 12, 14, h, m);
        let tu = |h, m| at(2026, 12, 15, h, m);
        let bare = "Mo 11:00+";
        check(bare, mo(9, 0), C, "2026-12-14T11:00");
        check(bare, mo(11, 0), U, "");
        check(bare, tu(4, 59), U, "");
        check(bare, tu(5, 0), C, "2026-12-21T11:00");
        let range = "Mo-Su 17:00-23:00+";
        check(range, mo(12, 0), C, "2026-12-14T17:00");
        // Nobody knows that it closes at eleven.
        check(range, mo(18, 0), O, "");
        check(range, mo(23, 0), U, "");
        check(range, tu(4, 0), U, "");
        check(range, tu(6, 0), C, "2026-12-15T17:00");
        check("Mo 11:00-14:00,18:00+", mo(12, 0), O, "2026-12-14T14:00");
        check("Mo 11:00-14:00+,18:00-20:00", mo(19, 0), O, "");
        check("Mo 22:00-06:00+", tu(7, 0), U, "");
        check("Mo-Su 11:00+; Mo off", mo(12, 0), C, "2026-12-15T11:00");
        check("Mo 09:00-sunset+", mo(10, 0), O, "");
    }

    #[test]
    fn months_and_dates() {
        let summer = "Apr-Sep 10:00-20:00; Oct-Mar 10:00-17:00";
        check(summer, at(2026, 7, 6, 19, 0), O, "2026-07-06T20:00");
        check(summer, at(2026, 12, 14, 19, 0), C, "2026-12-15T10:00");
        check("Jun 15-Sep 15: Mo-Su 10:00-19:00", at(2026, 6, 14, 12, 0), C, "2026-06-15T10:00");
        check("Nov-Feb Sa,Su 11:00-16:00", at(2026, 1, 10, 12, 0), O, "2026-01-10T16:00");
        check("Mo-Sa 10:00-20:00; Dec 24 10:00-14:00; Dec 25 off", at(2026, 12, 24, 15, 0), C, "");
        check("Mo-Sa 10:00-20:00; Dec 25 off", at(2026, 12, 25, 12, 0), C, "");
        // December 26 is a Saturday: the weekday rule for the date does not apply then.
        check("Mo-Sa 10:00-20:00; Dec 24-31 Mo-Fr 10:00-14:00", at(2026, 12, 26, 12, 0), U, "");
    }

    #[test]
    fn holidays() {
        let xmas = at(2026, 12, 25, 12, 0);
        check("Mo-Sa 09:00-20:00", xmas, U, "");
        check("Mo-Sa 09:00-20:00; PH off", xmas, C, "2026-12-28T09:00");
        check("Mo-Sa 09:00-20:00; Su,PH 10:00-13:00", xmas, O, "2026-12-25T13:00");
        check("24/7", xmas, O, "");
        check("24/7; PH off", xmas, C, "2026-12-27T00:00");
        // On the day before: the change behind the unknown day is not claimed.
        check("Mo-Sa 09:00-20:00", at(2026, 12, 24, 21, 0), C, "");
        // In a country without a calendar every holiday rule is unknown.
        assert_eq!(status("Mo-Fr 09:00-17:00; PH off", at(2026, 7, 6, 12, 0), 0, "TR", HAMBURG).0, U);
        // Where it says the same for all days, none is needed.
        let park = |h| status("Mo-Su,PH 08:00-20:00", at(2026, 7, 14, h, 0), 0, "FR", HAMBURG).0;
        assert_eq!((park(12), park(21)), (O, C));
    }

    /// `Y` = holiday, `N` = none, `?` = depends on where one is or on the year.
    fn days_are(country: &str, place: LatLon, y: i64, list: &str) {
        for item in list.split_whitespace() {
            let (md, want) = item.split_once('=').unwrap();
            let (m, d) = md.split_once('-').unwrap();
            let got = holiday(at(y, m.parse().unwrap(), d.parse().unwrap(), 0, 0) / 86400, country, place);
            assert_eq!(match got { Some(true) => "Y", Some(false) => "N", None => "?" }, want, "{country} {place:?} {y}-{md}");
        }
    }

    const BARCELONA: LatLon = [41.39, 2.17];
    const MADRID: LatLon = [40.42, -3.70];
    const DENIA: LatLon = [38.84, 0.11];
    const MUNICH: LatLon = [48.14, 11.58];

    #[test]
    fn holidays_of_the_place() {
        // The official Spanish calendar 2027 (BOE-A-2026-21254).
        days_are("ES", BARCELONA, 2027, "1-6=Y 3-25=N 3-26=Y 3-29=Y 6-24=Y 9-11=Y 10-9=N 3-19=N 12-6=Y");
        days_are("ES", MADRID, 2027, "3-19=? 3-25=Y 3-29=N 5-2=Y 6-24=N 8-16=? 10-9=N 9-11=N");
        days_are("ES", DENIA, 2027, "3-19=Y 3-25=N 3-29=Y 6-24=? 10-9=Y 9-11=N 12-8=Y");
        // Elsewhere in Spain a day of some community stays open to doubt.
        days_are("ES", [37.39, -5.99], 2027, "3-1=? 3-25=? 10-9=? 10-12=Y 4-14=N");
        days_are("DE", HAMBURG, 2027, "1-6=N 5-27=N 10-31=Y 11-1=N 5-6=Y");
        days_are("DE", MUNICH, 2027, "1-6=? 3-8=? 5-27=? 8-15=? 10-31=? 11-1=? 11-17=? 10-3=Y 12-26=Y 7-6=N");
        days_are("FR", [48.86, 2.35], 2027, "3-26=N 3-29=Y 5-8=Y 5-6=Y 5-17=Y 7-14=Y 11-11=Y 12-26=N");
        days_are("FR", [48.58, 7.75], 2027, "3-26=? 12-26=?");
        days_are("IT", [44.13, 9.72], 2027, "4-25=Y 6-2=Y 10-4=Y 3-29=Y 5-17=N");
        days_are("NL", [52.37, 4.90], 2027, "4-27=Y 5-5=? 3-26=? 3-29=Y 5-17=Y");
        days_are("NL", [52.37, 4.90], 2025, "4-26=Y 4-27=N");
        days_are("PT", [38.72, -9.14], 2027, "2-9=? 3-26=Y 5-27=Y 6-10=Y 10-5=Y 6-13=N 12-26=N");
        days_are("PL", [50.06, 19.94], 2027, "5-3=Y 5-27=Y 11-11=Y 12-24=Y");
        days_are("CZ", [50.08, 14.43], 2027, "3-26=Y 5-8=Y 7-6=Y 11-17=Y 12-24=Y 6-2=N");
        days_are("GB", [55.95, -3.19], 2027, "1-1=Y 1-4=? 3-26=Y 3-29=? 5-3=Y 5-31=Y 8-2=? 8-30=? 11-30=? 12-27=? 12-28=? 7-6=N");
        days_are("US", [40.71, -74.0], 2027, "1-18=? 2-15=? 5-31=Y 6-18=? 7-4=Y 7-5=? 9-6=Y 10-11=? 11-11=? 11-25=Y 11-26=? 12-24=? 7-6=N");

        let shop = "Mo-Sa 09:00-18:00; PH off";
        let ask = |spec, country, place, t| status(spec, t, 0, country, place).0;
        assert_eq!(ask(shop, "ES", BARCELONA, at(2027, 6, 24, 12, 0)), C);
        assert_eq!(ask(shop, "ES", MADRID, at(2027, 10, 9, 12, 0)), O);
        assert_eq!(ask(shop, "DE", MUNICH, at(2027, 1, 6, 12, 0)), U);
        assert_eq!(ask(shop, "DE", HAMBURG, at(2027, 1, 6, 12, 0)), O);
        // Where both ways give the same day, the answer is known after all, as on this Sunday.
        assert_eq!(ask(shop, "DE", MUNICH, at(2027, 10, 31, 12, 0)), C);
        assert_eq!(ask("Mo-Su,PH 09:00-18:00", "DE", MUNICH, at(2027, 1, 6, 12, 0)), O);
        // Hours without a word on holidays keep counting on a day that only may be one, so a gate stays shut at night.
        assert_eq!(ask("06:00-22:00", "DE", MUNICH, at(2027, 11, 1, 3, 0)), C);
        assert_eq!(ask("Mo-Sa 09:00-18:00", "US", [40.71, -74.0], at(2027, 11, 2, 12, 0)), O);
        assert_eq!(ask("Mo-Sa 09:00-18:00", "DE", HAMBURG, at(2027, 5, 6, 12, 0)), U);
        assert_eq!(ask("Mo-Fr 09:00-18:00; PH off", "FR", HAMBURG, at(2027, 7, 6, 12, 0)), O);
        assert_eq!(ask("Mo-Sa 09:00-20:00; Su off; PH off", "NL", HAMBURG, at(2027, 7, 6, 12, 0)), O);
    }

    #[test]
    fn offset_is_applied() {
        let utc = at(2026, 12, 14, 8, 30);
        assert_eq!(status("Mo 09:00-10:00", utc, 0, "DE", HAMBURG).0, C);
        assert_eq!(status("Mo 09:00-10:00", utc, 3600, "DE", HAMBURG), (O, Some("2026-12-14T10:00".into())));
    }

    /// Hamburg in mid-December, local time UTC+1: light from about 7:45 to 16:45, sun from 8:30 to 16:00.
    #[test]
    fn sun_times() {
        let now = |spec: &str, h, m| status(spec, at(2026, 12, 14, h, m) - 3600, 3600, "DE", HAMBURG).0;
        for (spec, open, close) in [("sunrise-sunset", (8, 30), (16, 4)), ("dawn-dusk", (7, 50), (16, 46)), ("Mo-Fr 08:00-Dusk; Sa,Su off", (8, 0), (16, 46))] {
            assert_eq!((now(spec, open.0, open.1), now(spec, close.0, close.1 - 6), now(spec, close.0, close.1)), (O, O, C), "{spec}");
            assert_eq!(now(spec, 7, 30), C, "{spec}");
        }
        // Midnight sun: nothing to go by.
        assert_eq!(status("sunrise-sunset", at(2026, 6, 21, 12, 0), 0, "DE", [78.0, 15.0]).0, U);
        assert_eq!(status("sunrise-sunset", i64::MAX, i32::MIN, "DE", HAMBURG).0, U);
    }

    #[test]
    fn anything_else_is_unknown() {
        for s in [
            "", "Mo-Fr", "(sunrise+01:00)-sunset", "sunrise+01:00-sunset", "Mo-Fr 09:00+18:00", "+", "09:00-18:00++", "sunset", "09:00-sunset-00:30", "\"nach Vereinbarung\"",
            "Mo-Fr 09:00-18:00 \"Küche bis 17 Uhr\"", "Su[1] 10:00-12:00", "week 1-10 Mo 10:00-12:00", "2026 Mo 10:00-12:00",
            "Mo-Fr 09:00-18:00 || Sa 10:00-12:00", "SH off", "by appointment", "Mo-Fr 25:99-26:00", "24/8", "Mo-Fr 09-18",
            "Mo-Fr 09:00", "Mo- 09:00-18:00", "Apr- 09:00-18:00", ";;;", ",", "Mo-Fr 09:00-18:00,", "💥", "Mo 99999:00-1:00",
        ] {
            let got = status(s, at(2026, 12, 14, 12, 0), 0, "DE", HAMBURG);
            if s == "Mo-Fr 09:00-18:00," {
                assert_eq!(got.0, O, "trailing comma");
            } else {
                assert_eq!(got, (U, None), "{s}");
            }
        }
        let long = "Mo 10:00-12:00;".repeat(5000);
        status(&long, i64::MAX, i32::MIN, "DE", HAMBURG);
    }
}
