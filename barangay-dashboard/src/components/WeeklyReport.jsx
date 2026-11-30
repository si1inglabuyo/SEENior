import logoUrl from '../assets/logo.png'
import { triggerShort } from '../labels'
import { spanLabel } from '../reportData'

const OUTCOME_ROWS = [
  ['resolved', 'Resolved'],
  ['false_alarm', 'False alarm'],
  ['acknowledged', 'Acknowledged (family)'],
  ['attending', 'Responder attending'],
  ['open', 'Still open'],
]

// The office that issues the summary. The barangay's name comes from the signed-in account
// (or Settings); the office and its address are the pilot's OSCA.
const OFFICE = 'OFFICE OF THE SENIOR CITIZENS AFFAIRS (OSCA)'
const OFFICE_ADDRESS = ['Senior Citizens Office, TESDA Bldg., C.P. Garcia Avenue,', 'U.P. Diliman, Quezon City']

const day = (iso, opts) => new Date(`${iso}T00:00:00Z`).toLocaleDateString('en-US', { timeZone: 'UTC', ...opts })
const short = (iso) => day(iso, { day: 'numeric', month: 'short' })
const long = (iso) => day(iso, { day: 'numeric', month: 'short', year: 'numeric' })
const pct = (n, total) => (total ? `${Math.round((n / total) * 100)}%` : '—')

// One bar per day, week or month (reportData.buckets), labelled to match.
function barLabel(b, totalBars) {
  if (b.unit === 'month') return day(b.day, { month: 'short' })
  if (b.unit === 'week') return short(b.day)
  return totalBars === 7 ? day(b.day, { weekday: 'short' }) : short(b.day)
}

function PeriodChart({ perDay }) {
  const peak = Math.max(1, ...perDay.map((d) => d.count))
  const width = 720
  const band = (width - 40) / Math.max(1, perDay.length)
  const bar = Math.min(64, band * 0.6)
  return (
    <svg className="rpt-chart" viewBox={`0 0 ${width} 150`} role="img" aria-label="Alerts per period">
      <line x1="20" y1="118" x2={width - 20} y2="118" stroke="#3a3a3a" />
      {perDay.map((d, i) => {
        const cx = 20 + band * i + band / 2
        const h = Math.round((d.count / peak) * 80)
        return (
          <g key={d.day}>
            {d.count > 0 && <rect x={cx - bar / 2} y={118 - h} width={bar} height={h} fill="#e8843c" />}
            <text x={cx} y={112 - h} textAnchor="middle" fontSize="12" fill="#1a1a1a">{d.count}</text>
            <text x={cx} y="136" textAnchor="middle" fontSize={perDay.length > 10 ? 10 : 12} fill="#1a1a1a">
              {barLabel(d, perDay.length)}
            </text>
          </g>
        )
      })}
    </svg>
  )
}

function Section({ n, title, children, className = '' }) {
  return (
    <section className={`lh-sec ${className}`}>
      <h2>{n}. {title}</h2>
      {children}
    </section>
  )
}

// The barangay summary on the OSCA letterhead, laid out for A4. A week (Mon-Sun) or any date
// range; figures from reportData.buildSummary.
export default function WeeklyReport({ data, generatedAt, barangay, weekly = true }) {
  const r = data
  const triggers = Object.entries(r.triggers).sort((a, b) => b[1] - a[1])
  const resolved = r.outcomes.resolved || 0
  const falseAlarms = r.outcomes.false_alarm || 0
  const unit = weekly ? 'week' : 'period'
  const chartTitle = r.perDay[0]?.unit === 'month' ? 'Alerts per month' : r.perDay[0]?.unit === 'week' ? 'Alerts per week' : 'Alerts per day'
  const name = (barangay || 'Barangay').toUpperCase()
  const heading = name.startsWith('BARANGAY') ? name : `BARANGAY ${name}`

  return (
    <article className="rpt lh">
      <header className="lh-head">
        <img src={logoUrl} alt="SEENior" className="lh-logo" />
        <div className="lh-office">
          <div className="lh-brgy">{heading}</div>
          <div className="lh-osca">{OFFICE}</div>
          {OFFICE_ADDRESS.map((line) => <div key={line} className="lh-addr">{line}</div>)}
        </div>
        <div className="lh-no">No. <span /></div>
      </header>
      <h1 className="lh-title">SEENior {weekly ? 'WEEKLY SUMMARY' : 'SUMMARY REPORT'}</h1>

      <div className="lh-frame">
        <div className="lh-meta">
          <div><b>{weekly ? 'WEEK OF' : 'PERIOD'}</b><span>{short(r.fromIso)} – {long(r.toIso)}{weekly ? '' : ` (${r.days} days)`}</span></div>
          <div><b>GENERATED</b><span>{generatedAt}</span></div>
        </div>

        <Section n={1} title="At a glance">
          <div className="lh-kpis">
            <div><b>{r.total}</b><span>Escalated alerts</span></div>
            <div><b>{resolved}</b><span>Resolved</span></div>
            <div><b>{falseAlarms}</b><span>False alarms{r.falseShare !== null ? ` (${r.falseShare}%)` : ''}</span></div>
            <div><b>{spanLabel(r.response.barangay.avg)}</b><span>Avg alert → barangay</span></div>
            <div><b>{r.roster.registered}</b><span>Registered seniors</span></div>
          </div>
        </Section>

        <Section n={2} title={chartTitle}>
          <div className="lh-chartbox"><PeriodChart perDay={r.perDay} /></div>
        </Section>

        <div className="lh-cols">
          <Section n={3} title="By trigger">
            {triggers.length === 0 ? (
              <p className="muted">No alerts this {unit}.</p>
            ) : (
              <table className="lh-table">
                <thead><tr><th>Trigger</th><th className="n">Alerts</th></tr></thead>
                <tbody>
                  {triggers.map(([t, n]) => (
                    <tr key={t}><td>{triggerShort(t)}</td><td className="n">{n}</td></tr>
                  ))}
                </tbody>
              </table>
            )}
          </Section>
          <Section n={4} title="By outcome">
            <table className="lh-table">
              <thead><tr><th>Outcome</th><th className="n">Alerts</th><th className="n">%</th></tr></thead>
              <tbody>
                {OUTCOME_ROWS.map(([key, label]) => (
                  <tr key={key}>
                    <td>{label}</td>
                    <td className="n">{r.outcomes[key] || 0}</td>
                    <td className="n">{pct(r.outcomes[key] || 0, r.total)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </Section>
        </div>

        <Section n={5} title="Risk level">
          <table className="lh-table lh-risk">
            <tbody>
              <tr>
                <th>High</th><td className="n">{r.risk.high || 0}</td>
                <th>Medium</th><td className="n">{r.risk.medium || 0}</td>
                {r.risk.low ? <><th>Low</th><td className="n">{r.risk.low}</td></> : null}
              </tr>
            </tbody>
          </table>
        </Section>

        <Section n={6} title="Response times">
          <table className="lh-table">
            <thead><tr><th>Step</th><th className="n">Average</th><th className="n">Slowest</th><th className="n">Alerts</th></tr></thead>
            <tbody>
              {[
                ['Alert → family notified', r.response.family],
                ['Alert → barangay notified', r.response.barangay],
                ['Barangay notified → acknowledged', r.response.ack],
                ['Alert → resolved', r.response.resolved],
              ].map(([label, row]) => (
                <tr key={label}>
                  <td>{label}</td>
                  <td className="n">{spanLabel(row.avg)}</td>
                  <td className="n">{spanLabel(row.max)}</td>
                  <td className="n">{row.n}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </Section>

        <div className="lh-cols">
          <Section n={7} title="Alerts per pook">
            {r.perPook.length === 0 ? (
              <p className="muted">No alerts this {unit}.</p>
            ) : (
              <table className="lh-table">
                <thead><tr><th>Pook</th><th className="n">Alerts</th></tr></thead>
                <tbody>
                  {r.perPook.map(([pook, n]) => (
                    <tr key={pook}><td>{pook}</td><td className="n">{n}</td></tr>
                  ))}
                </tbody>
              </table>
            )}
          </Section>
          <Section n={8} title="Roster snapshot">
            <table className="lh-table">
              <thead><tr><th>Roster</th><th className="n">Seniors</th></tr></thead>
              <tbody>
                <tr><td>Registered seniors</td><td className="n">{r.roster.registered}</td></tr>
                <tr><td>Phone not seen in 24 h</td><td className="n">{r.roster.notSeen24h}</td></tr>
                <tr><td>Inactive on roster</td><td className="n">{r.roster.inactive}</td></tr>
              </tbody>
            </table>
          </Section>
        </div>

        <Section n={9} title={`Compared with the ${unit} before (${short(r.previous.from)} – ${short(r.previous.to)})`}>
          <table className="lh-table">
            <thead><tr><th>Measure</th><th className="n">Before</th><th className="n">This {unit}</th></tr></thead>
            <tbody>
              <tr><td>Escalated alerts</td><td className="n">{r.previous.total}</td><td className="n">{r.total}</td></tr>
              <tr>
                <td>False-alarm share</td>
                <td className="n">{r.previous.falseShare === null ? '—' : `${r.previous.falseShare}%`}</td>
                <td className="n">{r.falseShare === null ? '—' : `${r.falseShare}%`}</td>
              </tr>
              <tr>
                <td>Average alert → resolved</td>
                <td className="n">{spanLabel(r.previous.resolvedAvg)}</td>
                <td className="n">{spanLabel(r.response.resolved.avg)}</td>
              </tr>
            </tbody>
          </table>
        </Section>

        <div className="lh-sig">
          <div><b>PREPARED BY:</b> <small>(Responder)</small></div>
          <div><b>NOTED BY:</b> <small>(OSCA Officer)</small></div>
        </div>
      </div>

      <p className="rpt-conf">
        <b>CONFIDENTIAL.</b> For authorized barangay use only (RA 10173, Sec. 12(c)). Counts include
        only alerts that escalated past the senior; alerts the senior cancelled on their own phone are
        not recorded in the cloud, so totals understate all detections. SEENior detects behavioral
        deviation and is not a medical diagnostic tool.
      </p>
    </article>
  )
}
