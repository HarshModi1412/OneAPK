"""Stands in for the `jiter` package, which has no Android build.

The openai library imports it as it loads, and calls it only to read half-finished
JSON while streaming a structured answer. This app never streams.
"""
import json


def from_json(data, *, partial_mode=False, **_):
    if partial_mode:
        raise NotImplementedError("Reading partial JSON needs the real jiter package.")
    return json.loads(data)
