package com.mdt.maritime.ais;

/** AIS gives the kind of ship as a number from 20 to 99; files often keep the number. */
final class ShipTypes {

    private ShipTypes() {
    }

    /** The kind of ship in words, or the text as given when it is not a known number. */
    static String describe(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        int code;
        try {
            code = Integer.parseInt(type.strip());
        } catch (NumberFormatException e) {
            return type.strip();
        }
        return switch (code / 10) {
            case 2 -> "wing-in-ground craft";
            case 3 -> switch (code) {
                case 30 -> "fishing boat";
                case 31, 32 -> "towing vessel";
                case 33 -> "dredger";
                case 34 -> "diving vessel";
                case 35 -> "military ship";
                case 36 -> "sailing boat";
                case 37 -> "pleasure craft";
                default -> null;
            };
            case 4 -> "high-speed craft";
            case 5 -> switch (code) {
                case 50 -> "pilot boat";
                case 51 -> "search and rescue vessel";
                case 52 -> "tug";
                case 53 -> "port tender";
                case 55 -> "law enforcement vessel";
                case 58 -> "medical transport";
                default -> null;
            };
            case 6 -> "passenger ship";
            case 7 -> "cargo ship";
            case 8 -> "tanker";
            case 9 -> "other ship";
            default -> null;
        };
    }
}
