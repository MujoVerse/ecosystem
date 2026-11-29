import unittest

from mcf import Function


class ExhibitPlaybackTest(unittest.TestCase):
    def test_scaled_exhibit_defaults_to_pose(self):
        function = Function("fixture")
        function.exhibit("demo", 1, 2, 3, "east", scale=2)
        self.assertEqual(function.commands[0], "mujobots spawn demo 1.000 2.000 3.000 -90.0")
        self.assertIn("{scale:2.000f}", function.commands[1])
        self.assertIn("mujobots exhibit clip pose ", function.commands[2])

    def test_explicit_clip_is_preserved(self):
        function = Function("fixture")
        function.exhibit("demo", 1, 2, 3, "south", clip="dance", scale=2)
        self.assertIn("mujobots exhibit clip dance ", function.commands[-1])

    def test_unscaled_exhibit_keeps_pack_default(self):
        function = Function("fixture")
        function.exhibit("demo", 1, 2, 3, "north")
        self.assertEqual(len(function.commands), 1)


if __name__ == "__main__":
    unittest.main()
