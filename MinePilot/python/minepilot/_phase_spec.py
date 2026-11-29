"""Structural contract for cyclic-history walking and cyclic-ball models."""
import math

from .packs import relative, require


def output_width(spec):
    return len(spec["action"]["joints"]) + int(spec["observation"].get("layout") == "cyclic_history")


def validate_phase(spec):
    from ._policy_spec import vector
    observation, action = spec["observation"], spec["action"]
    require(observation.get("layout") == "cyclic_history" and observation.get("state_dtype") == "float32" and spec["actuation"]["type"] == "pd"
            and action.get("dtype") == "float32" and action.get("frequency") is True,
            "policy", "cyclic history requires float32 state/action and a frequency output")
    phase = observation["phase"]
    require("terms" not in observation and "history" not in observation,
            "policy", "cyclic observation uses phase.history and its declared layout")
    n = len(action["joints"])
    require(type(phase["history"]) is int and phase["history"] > 0, "policy", "positive phase history")
    require(len(phase["joint_limits"]) == n, "policy", "phase joint limits")
    for pair in phase["joint_limits"]:
        low, high = vector(pair, 2, "phase joint limits")
        require(low <= high, "policy", "ordered phase joint limits")
    for key in ("base_frequency", "velocity_scale", "velocity_change_limit", "stop_delay", "stop_forward",
                "ball_position_limit", "old_ball_reset_distance"):
        require(vector(phase[key], 1, key)[0] > 0, "policy", "positive phase " + key)
    frequency = vector(phase["frequency_clip"], 2, "frequency clip")
    require(frequency[0] <= frequency[1] and phase["base_frequency"] + frequency[0] > 0,
            "policy", "positive ordered cycle frequency")
    vector(phase["slow_command"], 3, "slow command")
    require(len(phase["soles"]) == 2 and all(s["body"] in spec["bodies"] for s in phase["soles"]),
            "policy", "two declared sole bodies")
    for sole in phase["soles"]:
        vector(sole["offset"], 3, "sole offset")
    skill = spec.get("ball_skill")
    if skill is not None:
        require(skill["handoff"] == "shared_phase", "policy", "cyclic ball handoff must share phase state")
        ball_action = skill["action"]
        require(ball_action["joints"] == action["joints"] and ball_action.get("frequency") is True
                and ball_action.get("dtype") == "float32", "policy", "shared phase requires the same ordered joints and frequency channel")
        for key, default in (("scale", 1), ("bias", 0), ("offset", 0)):
            vector(ball_action.get(key, default), n, "ball action " + key)
        if "clip" in ball_action:
            low, high = vector(ball_action["clip"], 2, "ball action clip")
            require(low <= high, "policy", "ordered ball action clip")
        require(0 < ball_action.get("filter", 1) <= 1, "policy", "ball action filter")
        obs, net = skill["observation"], skill["model"]
        require(obs["layout"] == "cyclic_ball", "policy", "cyclic ball observation layout")
        if "clip" in obs:
            low, high = vector(obs["clip"], 2, "ball observation clip")
            require(low <= high, "policy", "ordered ball observation clip")
        for key in ("position_scale", "velocity_scale", "velocity_limit", "speed_scale"):
            require(vector(obs[key], 1, key)[0] > 0, "policy", "positive ball " + key)
        require(all(v in (0, 1) for v in vector(obs["flags"], 3, "ball flags")), "policy", "binary ball flags")
        distance = vector(skill["entry"]["distance"], 1, "entry distance")[0]
        hysteresis = vector(skill["entry"]["hysteresis"], 1, "entry hysteresis")[0]
        require(0 <= hysteresis < distance and vector(skill["exit"]["unseen_seconds"], 1, "ball age")[0] > 0,
                "policy", "ball entry/exit envelope")
        if "approach" in skill:
            approach = skill["approach"]
            for key in ("speed", "turn_gain", "turn_before_angle"):
                require(vector(approach[key], 1, key)[0] > 0, "policy", "positive ball approach " + key)
            require(approach["turn_before_angle"] <= math.pi, "policy", "ball approach turn angle")
        low, high = vector(skill["speed"], 2, "ball speed")
        require(0 < low <= high, "policy", "positive ordered ball speed")
        relative(net["file"])
        for key in ("input_dtype", "output_dtype"):
            require(net.get(key, "float32") == "float32", "policy", "ball model " + key)
        require(all(type(v) is int and v > 0 for key in ("input_shape", "output_shape") for v in net[key]),
                "policy", "integer ball tensor shape")
        require(net["input_shape"] == [1, 23 + 3*n] and net["output_shape"] == [1, n+1]
                and all(isinstance(net.get(k), str) and net[k] for k in ("input", "output")),
                "policy", "cyclic ball tensor contract")
    return phase["history"] * (8 + 2*n) + n + 12
