"""Keeps a RabbitMQ consumer attached for the life of the process (OBS-4).

``lifespan`` used to call ``consumer.start()`` exactly once. If the broker was down at that moment (a restart, or the
container starting first) the failure was logged, the "connected" flag stayed False for good and nothing ever tried
again - the worker needed a manual restart. ``supervise`` retries with a capped back-off until the consumer is up, and
keeps watching: if the connection is later lost for good (aio-pika's robust connection gives up or was closed) it is
rebuilt. Readiness reads the consumer's live state rather than a flag set once.
"""
import asyncio
import logging
from typing import Protocol

logger = logging.getLogger(__name__)


class Supervised(Protocol):
    name: str

    @property
    def is_connected(self) -> bool: ...

    async def start(self) -> None: ...

    async def stop(self) -> None: ...


async def supervise(
    consumer: Supervised,
    *,
    initial_delay: float = 2.0,
    max_delay: float = 30.0,
    check_interval: float = 5.0,
    stop_event: asyncio.Event | None = None,
) -> None:
    """Run until ``stop_event`` is set (or the task is cancelled)."""
    stop_event = stop_event or asyncio.Event()
    delay = initial_delay
    started = False
    while not stop_event.is_set():
        if not started:
            try:
                await consumer.start()
                started = True
                delay = initial_delay
                logger.info("%s connected", consumer.name)
            except asyncio.CancelledError:
                raise
            except Exception:  # noqa: BLE001 - any failure to attach is retried
                logger.exception("%s could not connect; retrying in %.0fs", consumer.name, delay)
                try:
                    await consumer.stop()  # release a half-open connection before the next attempt
                except Exception:  # noqa: BLE001
                    pass
                await _sleep(stop_event, delay)
                delay = min(delay * 2, max_delay)
                continue
        elif not consumer.is_connected:
            logger.warning("%s lost its connection and did not recover; rebuilding", consumer.name)
            try:
                await consumer.stop()
            except Exception:  # noqa: BLE001
                pass
            started = False
            continue
        await _sleep(stop_event, check_interval)


async def _sleep(stop_event: asyncio.Event, seconds: float) -> None:
    try:
        await asyncio.wait_for(stop_event.wait(), timeout=seconds)
    except asyncio.TimeoutError:
        pass
