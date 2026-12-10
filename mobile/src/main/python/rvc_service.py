"""Import-time contract for app.py; AndroidRvcService replaces this class before use."""

MAX_MODEL_BYTES = 128 * 1024**2
MAX_INDEX_BYTES = 256 * 1024**2


class RVCService:
    def __init__(self, *args, **kwargs):
        raise RuntimeError('Androidの端末内RVC実装を初期化できませんでした。')
