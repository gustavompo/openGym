import { beforeEach, describe, expect, it, vi } from 'vitest'
import {
  LAUNCH_POLICY,
  _resetWearLaunch,
  launchKeys,
  launchTriggerFor,
  maybeLaunchWatch,
  setWearLaunchDriver,
  setsDoneTotal,
  wearLaunchStatus,
} from './wear-launch.js'

// The projection shape `wear-projection.js` produces (only the fields the trigger reads matter).
const proj = ({ workout = null, rest = null } = {}) => ({
  workout,
  rest: { running: false, endsAt: null, ...rest },
})
const workout = startedAt => ({ id: 'w1', startedAt })
/** A session whose exercises carry the given done counts — the only field the set-completed edge reads. */
const session = (done = [], startedAt = 1000) => ({
  id: 'w1',
  startedAt,
  entries: done.map((setsDone, index) => ({ index, name: `e${index}`, setsDone, setsTotal: 4 })),
})

describe('wear-launch trigger policy', () => {
  beforeEach(() => {
    _resetWearLaunch()
  })

  it('is off by default for the every-frame alternative', () => {
    expect(LAUNCH_POLICY.onEveryFrame).toBe(false)
  })

  it('launches on a workout becoming active, and not again for the same workout', () => {
    expect(launchTriggerFor(proj({ workout: workout(1000) }), { workoutKey: null, restKey: null })).toBe(
      'workout-start'
    )
    expect(launchTriggerFor(proj({ workout: workout(1000) }), { workoutKey: '1000', restKey: null })).toBe(null)
  })

  it('does NOT launch on a rest start, which is the whole point of the workout-start trigger', () => {
    // Same workout (already launched at its start), a rest begins — no second launch.
    const resting = proj({ workout: workout(1000), rest: { running: true, endsAt: 5000 } })
    expect(launchTriggerFor(resting, { workoutKey: '1000', restKey: null })).toBe(null)
    // A second, genuinely new rest is still not a trigger.
    const next = proj({ workout: workout(1000), rest: { running: true, endsAt: 9000 } })
    expect(launchTriggerFor(next, { workoutKey: '1000', restKey: '5000' })).toBe(null)
  })

  it('launches on a rest start only when the optional onRestStart flag is turned on', () => {
    const on = LAUNCH_POLICY.onRestStart
    LAUNCH_POLICY.onRestStart = true
    try {
      const resting = proj({ workout: workout(1000), rest: { running: true, endsAt: 5000 } })
      expect(launchTriggerFor(resting, { workoutKey: '1000', restKey: null })).toBe('rest-start')
      // A second publish of the SAME rest (identical deadline) is not a new trigger.
      expect(launchTriggerFor(resting, { workoutKey: '1000', restKey: '5000' })).toBe(null)
    } finally {
      LAUNCH_POLICY.onRestStart = on
    }
  })

  it('prefers workout-start when both edges land in one publish', () => {
    const on = LAUNCH_POLICY.onRestStart
    LAUNCH_POLICY.onRestStart = true
    try {
      const both = proj({ workout: workout(1000), rest: { running: true, endsAt: 5000 } })
      expect(launchTriggerFor(both, { workoutKey: null, restKey: null })).toBe('workout-start')
    } finally {
      LAUNCH_POLICY.onRestStart = on
    }
  })

  it('does not launch on an idle projection', () => {
    expect(launchTriggerFor(proj(), { workoutKey: null, restKey: null })).toBe(null)
    expect(launchTriggerFor(proj(), { workoutKey: '1000', restKey: '5000' })).toBe(null)
  })

  it('keys a workout by startedAt, falling back to its id', () => {
    expect(launchKeys(proj({ workout: workout(1000) })).workoutKey).toBe('1000')
    expect(launchKeys(proj({ workout: { id: 'abc' } })).workoutKey).toBe('abc')
    expect(launchKeys(proj()).workoutKey).toBe(null)
    expect(launchKeys(proj()).restKey).toBe(null)
  })
})

describe('set-completed trigger', () => {
  beforeEach(() => {
    _resetWearLaunch()
  })

  it('launches when a set is marked done mid-workout', () => {
    // One set was already done, the phone ticks the next one: 1 -> 2.
    const after = proj({ workout: session([2, 0]) })
    expect(launchTriggerFor(after, { workoutKey: '1000', restKey: null, setsKey: 1 })).toBe('set-completed')
  })

  it('counts every exercise, so a tick on any of them is the same edge', () => {
    // The tick lands on the fourth exercise: its own row is 1/4, the session total went 5 -> 6.
    const before = proj({ workout: session([2, 2, 1, 0]) })
    const after = proj({ workout: session([2, 2, 1, 1]) })
    expect(setsDoneTotal(before.workout)).toBe(5)
    expect(setsDoneTotal(after.workout)).toBe(6)
    expect(launchTriggerFor(after, { workoutKey: '1000', restKey: null, setsKey: 5 })).toBe('set-completed')
  })

  it('does not relaunch for a republish of the same done count', () => {
    const same = proj({ workout: session([2, 1]) })
    expect(launchTriggerFor(same, { workoutKey: '1000', restKey: null, setsKey: 3 })).toBe(null)
  })

  it('does not launch when a set is unticked', () => {
    const unticked = proj({ workout: session([2, 1]) })
    expect(launchTriggerFor(unticked, { workoutKey: '1000', restKey: null, setsKey: 4 })).toBe(null)
  })

  it('does not launch on the first publish after the link comes up mid-session', () => {
    // No previous count means "no edge", not "every set was just completed".
    const mid = proj({ workout: session([3, 2]) })
    expect(launchTriggerFor(mid, { workoutKey: '1000', restKey: null, setsKey: null })).toBe(null)
  })

  it('prefers workout-start when a brand-new workout already has a set done', () => {
    const fresh = proj({ workout: session([1, 0]) })
    expect(launchTriggerFor(fresh, { workoutKey: null, restKey: null, setsKey: null })).toBe('workout-start')
  })

  it('is a no-op when it does not apply to a workout without entries', () => {
    expect(setsDoneTotal(undefined)).toBe(null)
    expect(setsDoneTotal({ id: 'w1' })).toBe(null)
    expect(launchKeys(proj({ workout: workout(1000) })).setsKey).toBe(null)
  })

  it('drives one launch per tick, and the rate-limit floor swallows a tick inside it', async () => {
    const driver = vi.fn(() => Promise.resolve({ requested: true, attempted: 1, nodes: 1 }))
    setWearLaunchDriver(driver)
    // The workout starts and the first set is done in the same publish: one launch, the stronger edge.
    await maybeLaunchWatch(proj({ workout: session([1, 0]) }), 0)
    expect(driver).toHaveBeenCalledTimes(1)
    expect(driver).toHaveBeenLastCalledWith({ trigger: 'workout-start' })
    // A tick 5 s later is inside the 15 s floor: dropped by design, not deferred.
    await maybeLaunchWatch(proj({ workout: session([2, 0]) }), 5000)
    expect(driver).toHaveBeenCalledTimes(1)
    // The next tick after the floor launches, with the set edge's own name.
    await maybeLaunchWatch(proj({ workout: session([3, 0]) }), 20000)
    expect(driver).toHaveBeenCalledTimes(2)
    expect(driver).toHaveBeenLastCalledWith({ trigger: 'set-completed' })
    expect(wearLaunchStatus().setsKey).toBe(3)
  })
})

describe('wear-launch driver', () => {
  beforeEach(() => {
    _resetWearLaunch()
  })

  it('calls the driver once per trigger and reports the trigger name', async () => {
    const driver = vi.fn(() => Promise.resolve({ requested: true, attempted: 1, nodes: 1 }))
    setWearLaunchDriver(driver)
    for (const t of [0, 100, 200, 300]) await maybeLaunchWatch(proj({ workout: workout(1000) }), t)
    expect(driver).toHaveBeenCalledTimes(1)
    expect(driver).toHaveBeenCalledWith({ trigger: 'workout-start' })
    expect(wearLaunchStatus().result).toEqual({ requested: true, attempted: 1, nodes: 1 })
  })

  it('rate-limits two different triggers that land inside minIntervalMs', async () => {
    const driver = vi.fn(() => Promise.resolve({ requested: true }))
    setWearLaunchDriver(driver)
    await maybeLaunchWatch(proj({ workout: workout(1000) }), 0)
    // A SECOND workout (a genuinely different trigger) immediately after: inside the window, so
    // suppressed. This is what a burst of publishes must not be able to defeat.
    await maybeLaunchWatch(proj({ workout: workout(2000) }), LAUNCH_POLICY.minIntervalMs - 1)
    expect(driver).toHaveBeenCalledTimes(1)
    // Once the window has passed, the next new trigger goes through.
    await maybeLaunchWatch(proj({ workout: workout(3000) }), LAUNCH_POLICY.minIntervalMs + 1)
    expect(driver).toHaveBeenCalledTimes(2)
  })

  it('records the absence of a driver rather than throwing', async () => {
    await maybeLaunchWatch(proj({ workout: workout(1000) }), 0)
    expect(wearLaunchStatus().error).toBe('no driver')
    expect(wearLaunchStatus().hasDriver).toBe(false)
  })

  it('does not consume a trigger that arrives before the driver is installed', async () => {
    await maybeLaunchWatch(proj({ workout: workout(1000) }), 0)
    expect(wearLaunchStatus().workoutKey).toBe(null)
    const driver = vi.fn(() => Promise.resolve({ requested: true }))
    setWearLaunchDriver(driver)
    await maybeLaunchWatch(proj({ workout: workout(1000) }), 1)
    expect(driver).toHaveBeenCalledTimes(1)
    expect(driver).toHaveBeenCalledWith({ trigger: 'workout-start' })
  })

  it('records a driver failure instead of rejecting the publish path', async () => {
    setWearLaunchDriver(() => Promise.reject(new Error('no play services')))
    await expect(maybeLaunchWatch(proj({ workout: workout(1000) }), 0)).resolves.toEqual({ requested: false })
    expect(wearLaunchStatus().error).toBe('no play services')
  })

  it('never throws from the publish path when the projection is malformed', () => {
    setWearLaunchDriver(() => Promise.resolve({ requested: true }))
    expect(() => maybeLaunchWatch(undefined, 0)).not.toThrow()
    expect(() => maybeLaunchWatch({ rest: {} }, 0)).not.toThrow()
  })
})
