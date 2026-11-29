# Remote sensor views

Hold the robot remote (`/give @s mujobots:robot_remote`) and use it on a live
robot. **Joints** and **Depth** are read-only; neither needs **Connect** or
interrupts a driver.

**Joints** shows the server's measured joint positions and velocities, not
policy targets. The display uses degrees and degrees per second for hinges
and metres and metres per second for slides. A limit marker turns amber within
the outer 5% of a declared MJCF range and red outside that range. No range is
invented for an unlimited joint. Hover for full names and ranges; scroll or
use Page Up and Page Down. Joint data is sent only on this tab, at up to ten
periodic samples per second at 20 game ticks per second.

**Depth** follows the model's first-person mount. It samples a 41 by 31 pinhole
grid with a 75-degree horizontal field of view at up to five frames per
second at 20 client ticks per second. Each pixel measures distance along the
camera axis from 0.08 to 12 metres; dark unmarked pixels are no returns.
The center distance is displayed above the image.

The depth view uses the client world's block outline shapes and tracked entity
bounding boxes, excluding the selected robot. It ignores fluids and does not
render RGB, exact mesh silhouettes, or native MuJoCo geometry. It does not
request any world data beyond what is already synchronized to the client.
Neither view changes the robot pack format.
