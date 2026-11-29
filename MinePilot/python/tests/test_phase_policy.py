import copy
import json
import math
from pathlib import Path

import numpy as np
import pytest
from minepilot._phase_policy import PhaseState
from minepilot._policy_spec import validate_spec
from minepilot.packs import PackError


@pytest.fixture
def spec():
    return json.loads((Path(__file__).parent/'fixtures/cyclic-policy-spec.json').read_text())


def sensors():
    return dict(root=np.array([0, 0, .35, 1, 0, 0, 0, 0, 0, 0, .3, .4, .5]),
                q=np.array([.1, -.2]), dq=np.array([10., 0]), sole_height_difference=0)


def ball():
    return dict(position=np.array([4., 0], dtype=np.float32), velocity=np.array([4., 0], dtype=np.float32),
                visible=True, requested=True, heading=math.pi, speed=3.)


def test_source_boundary_seed_and_no_caller_mutation(spec):
    assert validate_spec(spec) == 134
    state=PhaseState(spec); sample=sensors(); state.observe(sample['q'], sample['dq'])
    values=ball(); values['position'][0]=.5
    before=copy.deepcopy(values)
    _, obs=state.build(sample, spec['default']['joint_pos'], [0, 0, 0], values)
    assert obs[8] == -1
    assert state.history[0, 3] == 0 and state.history[-1, 3] == np.float32(.3)
    assert state.filtered_velocity[0] == np.float32(math.radians(100))
    np.testing.assert_array_equal(values['position'], before['position'])
    np.testing.assert_array_equal(values['velocity'], before['velocity'])


def test_visible_ball_does_not_reactivate_stopped_skill(spec):
    state=PhaseState(spec); sample=sensors(); state.observe(sample['q'], sample['dq'])
    values=ball(); values.update(position=[.5, 0], requested=False)
    net, _=state.build(sample, spec['default']['joint_pos'], [0, 0, 0], values)
    assert not state.kicking and net==spec['models'][0]
    np.testing.assert_array_equal(state.old_ball, [.5, 0])


def test_default_zero_joint_offset(spec):
    del spec['action']['offset']
    assert validate_spec(spec) == 134
    state = PhaseState(spec)
    np.testing.assert_array_equal(state.offset, [0, 0])


def test_own_ball_transform_and_shared_imu(spec):
    spec['observation']['imu']={'quaternion':[0, 1, 0, 0]}
    spec['ball_skill']['action'].update(scale=.25, filter=.5)
    assert validate_spec(spec)==134
    state=PhaseState(spec); sample=sensors(); state.observe(sample['q'], sample['dq'])
    values=ball(); values['position']=[.5, 0]
    _, obs=state.build(sample, spec['default']['joint_pos'], [0, 0, 0], values)
    assert obs[2] == 1
    _, targets=state.apply([.4, -.5, .2], spec['default']['joint_pos'])
    np.testing.assert_allclose(targets, [.15, -.2625], atol=1e-7, rtol=0)


@pytest.mark.parametrize('change',[
    lambda s:s['observation']['phase'].update(history=10.5),
    lambda s:s['ball_skill']['model'].update(input_dtype='float64'),
    lambda s:s['ball_skill']['model'].update(output_dtype='float64'),
    lambda s:s['ball_skill']['model'].update(input_shape=[1,29.5]),
    lambda s:s['ball_skill'].update(approach={'speed':0, 'turn_gain':1.6, 'turn_before_angle':.7}),
    lambda s:s['ball_skill'].update(approach={'speed':.5, 'turn_gain':1.6, 'turn_before_angle':4.}),
])
def test_phase_schema_rejects_mismatched_contracts(spec,change):
    change(spec)
    with pytest.raises(PackError):validate_spec(spec)
