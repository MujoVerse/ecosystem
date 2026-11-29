import copy
import hashlib
import struct

import pytest

from minepilot._booster_recovery_spec import validate


def fixture(n=22):
    width = 12+4*n
    network = struct.pack("<5If", 0x31564D52, 2, width, n, 5, 0)
    network += struct.pack("<" + "f"*(2*width), *([0]*width+[1]*width))
    previous = width
    for rows in (2, 2, 2, 2, n):
        network += struct.pack("<2I", previous, rows) + b"\0"*(4*rows*(previous+1))
        previous = rows
    joints = ["joint_"+str(i) for i in range(n)]
    p = dict(format="mujobots-booster-recovery", version=1, robot="K1" if n == 22 else "T1",
             dofs=n, joints=joints, observation_width=width, control_dt=.02, physics_dt=.002,
             reference=[0]*n, kd=[1]*n, effort=[20]*n, q_min=[-3]*n, q_max=[3]*n,
             kp=[[40]*n, [40]*n], smoothing=0 if n == 22 else .8,
             prepare_seconds=1 if n == 22 else .9, velocity_scale=.1, prepare_velocity_limit=10,
             zero_action_indices=[0, 1], network="recovery.rvmlp",
             exported_network_sha256=hashlib.sha256(network).hexdigest(),
             variants={name: dict(direction=d, joint=[[0]*n]*2, grav=[[0, 0, -1]]*2, height=[[.5]]*2)
                       for d, name in enumerate(("facedown", "faceup"))})
    return p, joints, network


@pytest.mark.parametrize("n", [22, 23])
def test_independent_serial_shapes_are_supported(n):
    validate(*fixture(n))


@pytest.mark.parametrize("edit", [
    lambda p: p.update(dofs=23),
    lambda p: p.update(observation_width=101),
    lambda p: p.update(control_dt=.01),
    lambda p: p.update(physics_dt=.001),
    lambda p: p.update(prepare_seconds=.5),
    lambda p: p.update(zero_action_indices=[0, 0]),
    lambda p: p.update(zero_action_indices=[22]),
    lambda p: p.update(smoothing=1),
    lambda p: p["kd"].__setitem__(0, float("nan")),
    lambda p: p["effort"].__setitem__(0, 0),
    lambda p: p["variants"]["faceup"]["joint"].pop(),
    lambda p: p["joints"].reverse(),
])
def test_invalid_contract_is_rejected(edit):
    p, joints, network = fixture()
    p = copy.deepcopy(p)
    edit(p)
    with pytest.raises((ValueError, KeyError)):
        validate(p, joints, network)


def test_altered_or_truncated_network_is_rejected():
    p, joints, network = fixture()
    for changed in (network[:-1], network+b"\0", network[:-1]+b"\1"):
        with pytest.raises(ValueError):
            validate(p, joints, changed)


@pytest.mark.parametrize("n", [22, 23])
def test_source_specific_head_observations_and_substep_smoothing(n):
    np = pytest.importorskip("numpy")
    from minepilot._booster_recovery import observation, command
    p, _, _ = fixture(n)
    q = np.full(n, .2)
    obs = observation(p, 0, 0, np.zeros(n), [0, 0, -1], .5,
                      q, np.ones(n), [1, 0, 0, 0], [0, 0, 0], np.zeros(n))
    assert len(obs) == 12+4*n
    assert obs[6] == (0 if n == 22 else np.float32(-.2))
    first = command(p, 0, 2, np.ones(n), np.zeros(n), np.zeros(n), q, np.zeros(n))
    second = command(p, 0, 2, np.ones(n), np.zeros(n), first["smoothed"], q, np.zeros(n))
    assert second["smoothed"][2] == (np.float32(1) if n == 22 else np.float32(.36))
    ankles = [n-8, n-7, n-2, n-1]
    assert np.array_equal(first["targets"][ankles], q[ankles])
    assert np.allclose(first["feedforward"][ankles], (first["smoothed"][ankles]-q[ankles])*40)
