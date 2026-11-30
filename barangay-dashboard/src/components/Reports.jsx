import { useEffect, useState } from 'react'
import { api } from '../api'
import { recordAccess } from '../audit'
import { MAX_RANGE_DAYS, addDays, buildIncident, buildSenior, buildSummary, buildWeekly, lastCompleteWeek, mondayOf, rangeDays } from '../reportData'
import { dateTimeLabel } from '../format'
import { triggerShort } from '../labels'
import SectionCard from './SectionCard'
import WeeklyReport from './WeeklyReport'
import SeniorReport from './SeniorReport'
import IncidentReport from './IncidentReport'
import { IconChart } from '../icons'

const todayIso = () => new Date(Date.now() + 8 * 3600 * 1000).toISOString().slice(0, 10)

// The name on the letterhead: what Settings saved in this browser, else the account's barangay.
function savedBarangayName() {
  try {
    return JSON.parse(localStorage.getItem('seenior.barangayInfo') || '{}').name || ''
  } catch {
    return ''
  }
}

// Printable reports for the barangay. Built in the browser from the same endpoints the other
// screens use; "Print / Save as PDF" hands the page to the browser's print dialog.
export default function Reports({ onSessionLost }) {
  const [kind, setKind] = useState('weekly') // 'weekly' | 'range' | 'senior' | 'incident'
  const [barangay, setBarangay] = useState(savedBarangayName)
  const [weekStart, setWeekStart] = useState(() => lastCompleteWeek())
  const [seniors, setSeniors] = useState([])
  const [syncId, setSyncId] = useState('')
  const [toIso, setToIso] = useState(todayIso)
  const [fromIso, setFromIso] = useState(() => addDays(todayIso(), -29))
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [report, setReport] = useState(null)
  // The last 60 days of alerts that reached the cloud, newest first, for the incident picker.
  const [incidents, setIncidents] = useState([])
  const [alertId, setAlertId] = useState('')

  useEffect(() => {
    api('/barangay/seniors')
      .then(setSeniors)
      .catch((err) => {
        if (err.message.includes('expired')) onSessionLost()
        else setError(err.message)
      })
  }, [onSessionLost])

  useEffect(() => {
    if (barangay) return
    api('/auth/me')
      .then((me) => me.barangay && setBarangay(me.barangay))
      .catch(() => {})
  }, [barangay])

  useEffect(() => {
    if (kind !== 'incident') return
    const today = todayIso()
    api(`/barangay/alerts?scope=all&date_from=${addDays(today, -59)}&date_to=${today}`)
      .then((rows) => setIncidents([...rows].sort((a, b) => (a.created_at < b.created_at ? 1 : -1))))
      .catch((err) => {
        if (err.message.includes('expired')) onSessionLost()
        else setError(err.message)
      })
  }, [kind, onSessionLost])

  async function generate() {
    setBusy(true)
    setError('')
    setReport(null)
    const generatedAt = new Date().toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' })
    try {
      if (kind === 'weekly') {
        const monday = mondayOf(weekStart)
        const [alerts, roster] = await Promise.all([
          api(`/barangay/alerts?scope=all&date_from=${addDays(monday, -7)}&date_to=${addDays(monday, 6)}`),
          api('/barangay/seniors'),
        ])
        recordAccess('report_generated', { kind: 'weekly', week_start: monday })
        setReport({ kind, generatedAt, data: buildWeekly({ alerts, seniors: roster, weekStart: monday }) })
      } else if (kind === 'range') {
        if (fromIso > toIso) throw new Error('The start date is after the end date.')
        const days = rangeDays(fromIso, toIso)
        if (days > MAX_RANGE_DAYS) throw new Error('Choose a range of one year or less.')
        // The range plus the range of equal length before it, for the comparison.
        const [alerts, roster] = await Promise.all([
          api(`/barangay/alerts?scope=all&date_from=${addDays(fromIso, -days)}&date_to=${toIso}`),
          api('/barangay/seniors'),
        ])
        recordAccess('report_generated', { kind: 'range', from: fromIso, to: toIso })
        setReport({ kind, generatedAt, data: buildSummary({ alerts, seniors: roster, fromIso, toIso }) })
      } else if (kind === 'incident') {
        const alert = incidents.find((a) => a.sync_id === alertId)
        if (!alert) throw new Error('Choose an incident first.')
        recordAccess('report_generated', { kind: 'incident', alert_sync_id: alert.sync_id, sync_id: alert.senior_sync_id })
        setReport({ kind, generatedAt, alert, data: buildIncident(alert) })
      } else {
        if (!syncId) throw new Error('Choose a senior first.')
        if (fromIso > toIso) throw new Error('The start date is after the end date.')
        recordAccess('report_generated', { kind: 'senior', sync_id: syncId, from: fromIso, to: toIso })
        const detail = await api(`/barangay/seniors/${syncId}`)
        // The fingerprint is behavioural, so reading it is logged like the "View routine" click.
        recordAccess('routine_view', { sync_id: syncId })
        const routine = await api(`/seniors/${syncId}/routine`).catch(() => null)
        setReport({ kind, generatedAt, detail, routine, data: buildSenior({ detail, fromIso, toIso }) })
      }
    } catch (err) {
      if (err.message.includes('expired')) {
        onSessionLost()
        return
      }
      setError(err.message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <>
      <SectionCard icon={<IconChart />} title="Generate a report" className="rpt-controls">
        <div className="rpt-form">
          <label>
            Report
            <select value={kind} onChange={(e) => { setKind(e.target.value); setReport(null) }}>
              <option value="weekly">Weekly summary (whole barangay)</option>
              <option value="range">Summary for a date range (whole barangay)</option>
              <option value="senior">Senior summary (one person)</option>
              <option value="incident">Incident report (one alert)</option>
            </select>
          </label>
          {kind === 'weekly' ? (
            <label>
              Week starting (Monday)
              <input type="date" value={weekStart} onChange={(e) => e.target.value && setWeekStart(mondayOf(e.target.value))} />
            </label>
          ) : kind === 'range' ? (
            <>
              <label>
                From
                <input type="date" value={fromIso} max={toIso} onChange={(e) => e.target.value && setFromIso(e.target.value)} />
              </label>
              <label>
                To
                <input type="date" value={toIso} min={fromIso} onChange={(e) => e.target.value && setToIso(e.target.value)} />
              </label>
            </>
          ) : kind === 'incident' ? (
            <label>
              Incident
              <select value={alertId} onChange={(e) => setAlertId(e.target.value)}>
                <option value="">Choose…</option>
                {incidents.map((a) => (
                  <option key={a.sync_id} value={a.sync_id}>
                    {dateTimeLabel(a.created_at)} · {a.senior_name} · {triggerShort(a.trigger_type)}
                  </option>
                ))}
              </select>
            </label>
          ) : (
            <>
              <label>
                Senior
                <select value={syncId} onChange={(e) => setSyncId(e.target.value)}>
                  <option value="">Choose…</option>
                  {seniors.map((s) => (
                    <option key={s.sync_id} value={s.sync_id}>{s.last_name}, {s.first_name}</option>
                  ))}
                </select>
              </label>
              <label>
                From
                <input type="date" value={fromIso} max={toIso} onChange={(e) => setFromIso(e.target.value)} />
              </label>
              <label>
                To
                <input type="date" value={toIso} onChange={(e) => setToIso(e.target.value)} />
              </label>
            </>
          )}
          <button type="button" className="btn-primary" onClick={generate} disabled={busy}>
            {busy ? 'Generating…' : 'Generate'}
          </button>
          {report && (
            <button type="button" className="btn-outline" onClick={() => window.print()}>
              Print / Save as PDF
            </button>
          )}
        </div>
        {error && <p className="error">{error}</p>}
      </SectionCard>

      {report?.kind === 'weekly' && (
        <WeeklyReport data={report.data} generatedAt={report.generatedAt} barangay={barangay} weekly />
      )}
      {report?.kind === 'range' && (
        <WeeklyReport data={report.data} generatedAt={report.generatedAt} barangay={barangay} weekly={false} />
      )}
      {report?.kind === 'incident' && (
        <IncidentReport
          alert={report.alert}
          data={report.data}
          generatedAt={report.generatedAt}
         
        />
      )}
      {report?.kind === 'senior' && (
        <SeniorReport
          data={report.data}
          detail={report.detail}
          routine={report.routine}
          generatedAt={report.generatedAt}
         
        />
      )}
    </>
  )
}
