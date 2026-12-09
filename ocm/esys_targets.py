"""E-Sys connection targets, independent of the CAFD/FP definition series."""

TARGET_CHASSIS = {
    "F001": "F01 F02 F03 F04 F07 RR04 RR05 RR06",
    "F010": "F05 F06 F10 F11 F12 F13 F18",
    "F020": "F20 F21 F22 F23 F30 F31 F32 F33 F34 F35 F36 F80 F82 F83 F87 F88",
    "F025": "F15 F16 F25 F26 F85 F86",
    "F056": "F39 F45 F46 F47 F48 F49 F52 F54 F55 F56 F57 F60",
    "I001": "I01 I12 I15",
    "I020": "I20",
    "K001": ("K10 K18 K19 K21 K22 K23 K32 K33 K34 K35 K45 K46 K47 K48 K49 KM03 "
             "K50 K51 K52 K53 K54 K61 K63 K66 K67 K69 K80 K81 K82 K83 K84 KM09"),
    "KE01": "K07 K17",
    "KS01": "K02 K03 K08 K09 K60",
    "RR21": "RR21 RR22 RR25",
    "S15A": "F90 F97 F98 G01 G02 G11 G12 G13 G30 G31 G32 RR11 RR12 RR31",
    "S15C": "G08 G38",
    "S18A": ("F40 F42 F44 F91 F92 F93 F95 F96 G05 G07 G09 G14 G15 G16 G18 G20 "
             "G21 G22 G23 G24 G26 G28 G29 G42 G80 G81 G82 G83 G87"),
    "U006": "F65 F66 F67 F70 F74 F78 U06 U10 U11 U12 U25 U28",
}

CHASSIS_TARGET = {chassis: target for target, codes in TARGET_CHASSIS.items() for chassis in codes.split()}
TARGET_ALIASES = {"F010": "F10", "F020": "F20", "F025": "F25"}


def target_label(target):
    alias = TARGET_ALIASES.get(target)
    return f"{target} ({alias})" if alias else target
