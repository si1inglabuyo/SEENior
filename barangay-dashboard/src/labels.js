// Translates the API's short codes into wording a responder can read.
import { dispatchStepLabel } from './dispatch.js'

export const TRIGGER_LABEL = {
  inactivity: 'No movement for an unusual stretch',
  movement: 'Movement unlike their usual pattern',
  screen_idle: 'Phone untouched far longer than usual',
  charging: 'Charging pattern unlike their usual',
  sos: 'SOS pressed by the senior',
  ml_flag: "Whole day's pattern unusual for them",
  fall_pattern: 'Possible fall detected',
}

// Short forms of the trigger codes for tight spaces (chart labels). Unknown codes fall back to themselves.
export const TRIGGER_SHORT = {
  inactivity: 'No movement',
  movement: 'Unusual movement',
  screen_idle: 'Phone idle',
  charging: 'Charging pattern',
  sos: 'SOS',
  ml_flag: 'Daily pattern',
  fall_pattern: 'Possible fall',
}

// A pook is the area of the barangay a senior lives in. The sector (north / south of the
// Sunken Garden) is shown as a tooltip, since the name alone is what a responder looks for.
export const SECTOR_LABEL = { north: 'North sector', south: 'South sector' }

export function pookTitle(sector) {
  return SECTOR_LABEL[sector] || 'Pook'
}

export const STATUS_LABEL = {
  pending: 'Waiting for an answer',
  acknowledged: 'Family is handling it',
  escalated: 'Needs a welfare check',
  attending: 'A responder is attending',
  resolved: 'Closed',
  false_positive: 'False Alert',
}

// Every step name written by any tier (phone, family app, server clock). Unknown codes fall
// back to themselves so the timeline never drops entries.
export const STEP_LABEL = {
  escalated_family: 'Phone notified the family contact',
  escalated_family_server: 'No answer — server notified the family contact',
  delivered_family: 'Alert reached the cloud',
  push_received_family: 'Family contact received the alert by push notification',
  sms_sent_family: 'Family contact received the alert by SMS',
  acknowledged_family: 'Family acknowledged',
  escalated_barangay: 'Family requested a barangay welfare check',
  self_cancelled: 'Senior answered: safe',
  self_cancelled_senior: 'Senior answered: safe',
  auto_cleared_phone_use: 'Closed: senior used their phone',
  cancel_synced: "Senior's all-clear reached the cloud",
  resolved_family: 'Closed by family',
  acknowledged_barangay: 'Responder is attending',
  resolved_barangay: 'Closed by responder',
  false_positive_barangay: 'Marked a false alert by responder',
  // Added by the researchers after the pilot (2026-11-30) to alerts the responder closed as
  // resolved where the senior was safe; the responder's own step stays above it.
  reclassified_false_alarm: 'Reclassified as a false alert by the researchers',
}

// `escalated_barangay_auto` is one step code covering three different reasons the server's
// sweep (backend/app/api/escalation.py, sweep_overdue_alerts/barangay_deadline) can have for
// jumping straight to the barangay: an SOS press, a senior with no family contact at all, or
// an ordinary no-response timeout. Those reasons are written into `entry.reason` verbatim.
//
// The no-family case must never read as "no answer from family -- escalated": nobody was
// asked, so nobody failed to answer, and nothing was escalated *past* a tier. The alert
// went to the barangay first because it is the only tier this senior has. The same goes
// for `no_family_contact`, which on its own says nothing about what actually happened --
// so it carries the alert's trigger ("Possible fall detected", "No movement ...") as well.

const FAMILY_NOTIFIED = ['escalated_family', 'escalated_family_server']

// Did this alert go out with no family tier? Read from the timeline first -- the server's
// `no_family_contact` step, or its reason text -- because that records how the alert was
// actually routed. `senior_has_family_contact` is the senior's *current* state (they may
// have paired someone since), so it is only a fallback for older rows written before the
// sweep recorded the reason, and only when no family notification appears on the timeline.
function wentWithoutFamily(entry, alert) {
  if (entry && entry.reason && entry.reason.includes('No family contact')) return true
  const steps = (alert && alert.escalation_steps) || []
  if (steps.some((e) => e && e.step === 'no_family_contact')) return true
  if (steps.some((e) => e && FAMILY_NOTIFIED.includes(e.step))) return false
  return Boolean(alert) && alert.senior_has_family_contact === false
}

const hasStep = (alert, step) =>
  ((alert && alert.escalation_steps) || []).some((e) => e && e.step === step)

function escalatedBarangayAutoLabel(entry, alert) {
  const reason = entry && entry.reason
  const sos = (reason && reason.includes('SOS pressed')) || (alert && alert.trigger_type === 'sos')
  const alone = wentWithoutFamily(entry, alert)
  if (sos && alone) return 'SOS pressed — sent straight to barangay (no family contact linked)'
  if (sos) {
    // Name the channel the family actually got, read off the timeline; say nothing about it until known.
    const push = hasStep(alert, 'push_received_family')
    const text = hasStep(alert, 'sms_sent_family')
    const via = push && text ? ' (push and SMS)' : push ? ' (push)' : text ? ' (SMS)' : ''
    return `SOS pressed — family${via} and barangay notified at the same time`
  }
  if (alone) {
    // When the `no_family_contact` step is on the timeline it has already said what the
    // alert was; repeating it on the very next line is noise.
    if (hasStep(alert, 'no_family_contact')) return 'Sent straight to barangay — no family contact to notify'
    const what = alert ? triggerLabel(alert.trigger_type) : 'Alert'
    return `${what} — sent straight to barangay (no family contact linked)`
  }
  return 'No answer from family — escalated to barangay'
}

function noFamilyContactLabel(alert) {
  const what = alert ? triggerLabel(alert.trigger_type) : 'Alert raised'
  return `${what} — senior lives alone, no family contact to notify`
}

// Takes a full escalation_steps entry (not just the step code), plus the alert it belongs
// to, because a couple of step types need more than their name to say what happened -- see
// escalatedBarangayAutoLabel above. An unknown step code falls back to itself rather than
// vanishing.
export function stepLabel(entry, alert) {
  const step = (entry && entry.step) ?? entry
  if (step === 'escalated_barangay_auto') return escalatedBarangayAutoLabel(entry, alert)
  if (step === 'no_family_contact') return noFamilyContactLabel(alert)
  return STEP_LABEL[step] || dispatchStepLabel(entry) || step
}
export const triggerLabel = (trigger) => TRIGGER_LABEL[trigger] || trigger
export const triggerShort = (trigger) => TRIGGER_SHORT[trigger] || trigger
export const statusLabel = (status) => STATUS_LABEL[status] || status

// The four alert types in the Alert History filter. "Dispatch by Family" is not a trigger;
// it is how the incident reached the barangay (a real `escalated_barangay` step, as opposed
// to `escalated_barangay_auto`), so it is derived from trigger_type plus the timeline.
// "Potential Fall" is separate from "Anomaly" because a fall is not a deviation from the
// senior's routine; Layer 0 fires from Day 1.
export const CATEGORY_LABEL = {
  anomaly: 'Anomaly',
  potential_fall: 'Potential Fall',
  sos: 'SOS',
  dispatch_family: 'Dispatch by Family',
}

// The badge class for each category (index.css .type-badge-*). Anomaly uses the base style.
export const CATEGORY_CLASS = {
  anomaly: '',
  potential_fall: 'type-badge-fall',
  sos: 'type-badge-sos',
  dispatch_family: 'type-badge-dispatch',
}

// Mirrored by _alert_category() in backend/app/api/routes/barangay.py -- keep them in step.
export function alertCategory(alert) {
  if (alert.trigger_type === 'sos') return 'sos'
  if (alert.trigger_type === 'fall_pattern') return 'potential_fall'
  const steps = alert.escalation_steps || []
  if (steps.some((entry) => entry && entry.step === 'escalated_barangay')) return 'dispatch_family'
  return 'anomaly'
}

// "Attending" is not a stored status. Acknowledging leaves `status` as `escalated` and adds
// an `acknowledged_barangay` step, so an escalated alert with that step is open but claimed.
export function isAttending(alert) {
  return (
    alert.status === 'escalated' &&
    (alert.escalation_steps || []).some((entry) => entry && entry.step === 'acknowledged_barangay')
  )
}

// The status to show: the stored one, except a claimed incident reads "attending".
export const displayStatus = (alert) => (isAttending(alert) ? 'attending' : alert.status)
