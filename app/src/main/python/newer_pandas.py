"""Read tables that a newer pandas saved.

The website saved sales data with pandas 3, which writes text and date columns in
a way Android's pandas 2.1 cannot read, and the backend would then show the data as
missing. Here they are read as the ordinary text and date columns pandas 2 uses.
"""
import io
import pickle

import numpy as np
import pandas as pd


class _Column:
    """Stands in for pandas 3's text, date and category arrays while the file is being read."""

    values = kind = None

    def __setstate__(self, state):
        for part in state.values() if isinstance(state, dict) else state:
            if isinstance(part, np.ndarray):
                self.values = part
            elif isinstance(part, pd.CategoricalDtype):
                self.kind = part


def _plain(value):
    if not isinstance(value, _Column):
        return value
    if value.kind is not None:
        return pd.Categorical.from_codes(value.values, dtype=value.kind)
    return value.values if value.values.dtype.kind in "mM" else value.values.astype(object)


class _Reader(pickle.Unpickler):
    def find_class(self, module, name):
        if name == "StringDtype":
            return lambda *a, **k: np.dtype(object)
        if name in ("StringArray", "DatetimeArray", "TimedeltaArray", "Categorical"):
            return _Column
        real = super().find_class(module, name)
        if name == "__pyx_unpickle_NDArrayBacked":
            return lambda cls, *rest: _with_state(cls, rest) if cls is _Column else real(cls, *rest)
        if name == "_unpickle_block":
            return lambda values, *rest: real(_two_d(_plain(values), rest), *rest)
        if name in ("_new_Index", "_new_DatetimeIndex"):
            return lambda cls, d: real(cls, {k: _plain(v) for k, v in d.items()})
        return real


def _with_state(cls, rest):
    text = cls()
    if len(rest) > 1 and rest[1] is not None:
        text.__setstate__(rest[1])
    return text


def _two_d(values, rest):
    if isinstance(values, np.ndarray) and values.ndim == 1 and rest[-1] == 2:
        return values.reshape(1, -1)
    return values


def loads(data: bytes):
    frame = _Reader(io.BytesIO(data)).load()
    if isinstance(frame, pd.DataFrame):
        for name in frame.columns[frame.dtypes.map(lambda t: getattr(t, "kind", "") == "M")]:
            if frame[name].dt.tz is None:
                frame[name] = frame[name].astype("datetime64[ns]")
    return frame


dumps = pickle.dumps
