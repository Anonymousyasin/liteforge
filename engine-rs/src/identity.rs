//! Signup identity: name, gender, birthday, password and 2FA secret.
//! Name pools are the same multicultural lists the C++ engine shipped.

use crate::rng::{below, password, pick, twofa_secret};

pub struct Identity {
    pub first: String,
    pub last: String,
    pub password: String,
    pub twofa: String,
    pub gender: String,
    pub day: i32,
    pub month: i32,
    pub year: i32,
}

pub const FIRST_F: [&str; 40] = [
    "Amara", "Bella", "Camila", "Dahlia", "Elena", "Freya", "Gia", "Hazel", "Iris", "Jade",
    "Kiara", "Lena", "Maya", "Nina", "Olive", "Priya", "Quinn", "Rosa", "Sasha", "Tessa", "Uma",
    "Vera", "Wren", "Yara", "Zoe", "Aisha", "Bianca", "Chloe", "Dana", "Eva", "Fatima", "Gabriela",
    "Hana", "Isabella", "Julia", "Kira", "Lucia", "Mila", "Nadia", "Ola",
];

pub const FIRST_M: [&str; 40] = [
    "Adam", "Ben", "Caleb", "Diego", "Eli", "Felix", "Gabriel", "Hugo", "Ivan", "Jonah", "Kai",
    "Leo", "Marco", "Noah", "Omar", "Pablo", "Quentin", "Rafael", "Sam", "Theo", "Umar", "Victor",
    "Wes", "Xander", "Yusuf", "Zane", "Andre", "Bruno", "Carlos", "Daniel", "Emeka", "Finn",
    "George", "Hadi", "Isaac", "Jamal", "Kevin", "Luis", "Mateo", "Niko",
];

pub const LAST: [&str; 80] = [
    "Adams", "Alvarez", "Baker", "Bennett", "Brooks", "Carter", "Chen", "Clarke", "Costa", "Davis",
    "Diaz", "Evans", "Fischer", "Flores", "Foster", "Garcia", "Gomez", "Grant", "Green", "Hall",
    "Harris", "Hayes", "Hernandez", "Hughes", "Ito", "Jackson", "James", "Johnson", "Khan", "Kim",
    "King", "Lee", "Lewis", "Lopez", "Martin", "Martinez", "Miller", "Mitchell", "Moore", "Morales",
    "Murphy", "Nakamura", "Nelson", "Nguyen", "Novak", "Ortiz", "Parker", "Patel", "Perez",
    "Phillips", "Powell", "Ramirez", "Reed", "Reyes", "Rivera", "Roberts", "Robinson", "Rodriguez",
    "Ross", "Russell", "Sanchez", "Santos", "Scott", "Silva", "Singh", "Smith", "Stewart",
    "Taylor", "Thomas", "Thompson", "Torres", "Turner", "Walker", "Ward", "Watson", "White",
    "Williams", "Wilson", "Wright", "Young",
];

pub const MONTHS: [&str; 12] = [
    "January", "February", "March", "April", "May", "June", "July", "August", "September",
    "October", "November", "December",
];

pub fn make_identity() -> Identity {
    let female = below(2) == 0;
    let (first, gender) = if female {
        (pick(&FIRST_F).to_string(), "Female".to_string())
    } else {
        (pick(&FIRST_M).to_string(), "Male".to_string())
    };
    Identity {
        first,
        last: pick(&LAST).to_string(),
        password: password(14),
        twofa: twofa_secret(),
        gender,
        day: 1 + below(28) as i32,
        month: 1 + below(12) as i32,
        year: 1988 + below(17) as i32,
    }
}

pub fn dob_string(identity: &Identity) -> String {
    format!("{:04}-{:02}-{:02}", identity.year, identity.month, identity.day)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn identity_fields_are_in_range() {
        for _ in 0..50 {
            let id = make_identity();
            assert!((1..=28).contains(&id.day));
            assert!((1..=12).contains(&id.month));
            assert!((1988..=2004).contains(&id.year));
            assert!(id.gender == "Male" || id.gender == "Female");
            assert_eq!(id.twofa.len(), 32);
        }
    }

    #[test]
    fn dob_is_zero_padded() {
        let id = Identity {
            first: "A".into(),
            last: "B".into(),
            password: "x".into(),
            twofa: "x".into(),
            gender: "Male".into(),
            day: 3,
            month: 7,
            year: 1995,
        };
        assert_eq!(dob_string(&id), "1995-07-03");
    }
}
