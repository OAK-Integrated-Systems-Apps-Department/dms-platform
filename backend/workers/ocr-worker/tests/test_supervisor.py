"""OBS-4: a consumer whose first start() fails is retried until it connects, and rebuilt if the connection is lost."""
import asyncio

from ocr_worker.supervisor import supervise


class FakeConsumer:
    name = "fake"

    def __init__(self, failures: int):
        self.failures = failures
        self.starts = 0
        self.stops = 0
        self.connected = False

    @property
    def is_connected(self) -> bool:
        return self.connected

    async def start(self) -> None:
        self.starts += 1
        if self.failures > 0:
            self.failures -= 1
            raise ConnectionError("broker down")
        self.connected = True

    async def stop(self) -> None:
        self.stops += 1
        self.connected = False


async def _run(consumer, scenario):
    stop = asyncio.Event()
    task = asyncio.create_task(supervise(consumer, initial_delay=0.01, max_delay=0.02, check_interval=0.01, stop_event=stop))
    await scenario()
    stop.set()
    await asyncio.wait_for(task, 1)


def test_retries_until_the_broker_is_back():
    consumer = FakeConsumer(failures=3)

    async def scenario():
        for _ in range(200):
            if consumer.connected:
                return
            await asyncio.sleep(0.01)

    asyncio.run(_run(consumer, scenario))
    assert consumer.connected
    assert consumer.starts == 4


def test_rebuilds_after_a_lost_connection():
    consumer = FakeConsumer(failures=0)

    async def scenario():
        await asyncio.sleep(0.05)
        consumer.connected = False  # the robust connection gave up
        for _ in range(200):
            if consumer.starts >= 2 and consumer.connected:
                return
            await asyncio.sleep(0.01)

    asyncio.run(_run(consumer, scenario))
    assert consumer.starts >= 2 and consumer.connected
