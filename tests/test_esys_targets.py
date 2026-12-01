import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ocm"))
from esys_targets import CHASSIS_TARGET, TARGET_CHASSIS  # noqa: E402


class ConnectionTargets(unittest.TestCase):
    def test_f8x_and_related_chassis_share_connection_target(self):
        for chassis in ("F20", "F30", "F36", "F80", "F82", "F83", "F87", "F88"):
            with self.subTest(chassis=chassis):
                self.assertEqual(CHASSIS_TARGET[chassis], "F020")

    def test_connection_groups_can_span_definition_series(self):
        for chassis, target in (("F15", "F025"), ("F45", "F056"), ("F97", "S15A"),
                                ("G08", "S15C"), ("G82", "S18A"), ("G87", "S18A")):
            with self.subTest(chassis=chassis):
                self.assertEqual(CHASSIS_TARGET[chassis], target)

    def test_no_chassis_has_conflicting_targets(self):
        self.assertEqual(len(CHASSIS_TARGET), sum(len(codes.split()) for codes in TARGET_CHASSIS.values()))
