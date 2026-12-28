const $ = id => document.getElementById(id)
const pick = id => $(id).querySelector('input:checked').value
const engines = [
  ['reflekt', 'Reflekt'], ['full', 'Full'], ['lite', 'Lite'],
  ['reflektFull', 'Reflekt + Full'], ['reflektLite', 'Reflekt + Lite'],
]
const operations = {
  invoke: ['Call a cached method', 'Call a resolved method with a receiver and an Int argument.'],
  findAndInvoke: ['Find and call a method', 'Select the single member named plus on each call. Reflekt recognizes the constant name and can use a generated index.'],
  invokeDefault: ['Use a default argument', 'Invoke callBy with a prebuilt receiver map and omit the optional Int parameter.'],
  read: ['Read a property', 'Call KProperty1.get on a resolved property with the appropriate receiver.'],
  construct: ['Call a cached constructor', 'Call a resolved constructor with one Int argument.'],
  findAndConstruct: ['Find and call a constructor', 'Select the single constructor from a dynamic KClass on every call, then create the instance.'],
  metadata: ['Read isFinal', 'Read isFinal from a dynamic class. A class literal can instead become a compile-time constant.'],
  direct: ['Direct interface call', 'Call an interface method which delegates to the same implementation. This is the lower bound for rotating receivers.'],
}

function el(tag, text, cls) {
  const node = document.createElement(tag)
  if (text !== undefined) node.textContent = text
  if (cls) node.className = cls
  return node
}

function format(n, digits = 2) {
  return n.toLocaleString('en-US', { minimumFractionDigits: digits, maximumFractionDigits: digits })
}

function median(samples, key) {
  const values = samples.map(sample => sample[key]).sort((a, b) => a - b)
  return values[Math.floor(values.length / 2)]
}

function table(id, title, labels, rows) {
  const box = el('div', undefined, 'scroll')
  box.tabIndex = 0
  box.role = 'region'
  box.setAttribute('aria-label', title)
  const grid = el('table', undefined, 'metrics')
  grid.setAttribute('aria-label', title)
  const head = grid.createTHead().insertRow()
  for (const label of labels) {
    const th = el('th', label)
    th.scope = 'col'
    head.append(th)
  }
  const body = grid.createTBody()
  for (const [first, values, cls] of rows) {
    const row = body.insertRow()
    if (cls) row.className = cls
    const name = el('th')
    name.scope = 'row'
    name.append(first)
    row.append(name)
    for (const value of values) row.insertCell().append(value)
  }
  box.append(grid)
  $(id).replaceChildren(box)
}

function warmView(data) {
  const workload = pick('workload')
  const {warm, cpu} = data[workload]
  const metric = pick('metric')
  const time = metric === 'ns'
  const keys = Object.keys(operations).filter(key => key in warm.full)
  const select = $('operation')
  const requested = select.value || new URLSearchParams(location.search).get('op')
  const key = keys.includes(requested) ? requested : keys[0]
  select.replaceChildren(...keys.map(k => new Option(operations[k][0], k)))
  select.value = key
  const max = Math.max(...engines.map(([id]) => warm[id][key][metric]), 0.01)
  const num = n => time ? format(n) : n < 0.01 ? '≈ 0' : format(n, 1)
  const unit = time ? 'ns/op' : 'B/op'
  $('units').textContent = time ? 'Mean ± 95% fork CI, ns/op · Lower is faster' : 'Bytes allocated per operation · Lower is better'
  $('machine').textContent = cpu
  $('operation-note').textContent = operations[key][1]
  $('chart').setAttribute('aria-label', operations[key][0] + ', ' + unit)
  const bars = engines.map(([id, name]) => {
    const result = warm[id][key]
    const score = result[metric]
    const row = el('div', undefined, 'bar-row ' + id)
    const track = el('span', undefined, 'track')
    track.setAttribute('aria-hidden', 'true')
    const fill = el('span', undefined, 'fill')
    fill.style.width = (score < 0.01 ? 0 : score / max * 100) + '%'
    track.append(fill)
    const value = el('span', num(score), 'number')
    if (time && result.forkCI95 != null) {
      const error = format(result.forkCI95, result.forkCI95 < 0.01 ? 3 : 2)
      value.append(el('span', ' ± ' + error, 'error'))
    }
    value.append(el('span', time ? ' ns' : ' B', 'error'))
    row.append(el('span', name, 'engine'), track, value)
    return row
  })
  $('chart').replaceChildren(...bars)
  $('ratios').replaceChildren()
  const controls = warm.full.direct ? engines.map(([id]) => warm[id].direct.ns) : []
  const low = Math.min(...controls)
  const high = Math.max(...controls)
  if (time && controls.length && (low <= 0 || high > 1.25 * low)) {
    $('ratios').textContent = 'The same direct calls took ' + format(low) + ' to ' + format(high) +
      ' ns across engines. This run is too variable for speed ratios.'
  } else if (time && key !== 'direct') {
    for (const [numerator, denominator, label] of [
      ['full', 'reflekt', 'Full / Reflekt'], ['lite', 'reflekt', 'Lite / Reflekt'],
      ['lite', 'reflektLite', 'Lite / (Reflekt + Lite)'],
    ]) {
      const a = warm[numerator][key]
      const b = warm[denominator][key]
      const text = el('span', label + ' ')
      text.append(el('strong', format(a.ns / b.ns) + '×'))
      if (Math.abs(a.ns - b.ns) <= a.forkCI95 + b.forkCI95) text.append(' (intervals overlap)')
      $('ratios').append(text)
    }
  }
  table('matrix', 'All warm ' + unit, ['Operation · ' + unit, ...engines.map(([_, name]) => name)], keys.map(k => {
    const button = el('button', operations[k][0])
    button.type = 'button'
    button.setAttribute('aria-pressed', String(k === key))
    button.onclick = () => {
      select.value = k
      warmView(data)
      select.focus({ preventScroll: true })
      $('warm').scrollIntoView()
    }
    return [button, engines.map(([id]) => num(warm[id][k][metric])), k === key ? 'selected' : '']
  }))
  share()
}

function share() {
  if (location.protocol === 'file:') return
  const url = new URL(location.href)
  const parameters = [
    ['workload', pick('workload'), 'api'], ['op', $('operation').value, 'invoke'],
    ['metric', pick('metric'), 'ns'], ['count', pick('count'), '500'],
    ['wall', $('wall').checked ? '1' : '0', '0'],
  ]
  for (const [key, value, initial] of parameters) {
    if (value === initial) url.searchParams.delete(key)
    else url.searchParams.set(key, value)
  }
  if (url.href !== location.href) history.replaceState(null, '', url)
}

function scale(data) {
  if (data.scale.scaleProtocol === 1) {
    $('scale-warmup').textContent = 'Each size used a separate Gradle daemon. Five warm-up pairs per engine preceded sampling.'
  }
  const count = pick('count')
  const group = data.scale.results[count]
  const timer = $('wall').checked ? 'wallMs' : 'kotlinMs'
  const rows = [...engines, ['reflektNarrow', 'Reflekt · selected']].map(([id, name]) => {
    const result = group[id]
    const {jarBytes, dependencies} = result.size
    const added = Object.entries(dependencies)
      .filter(([file]) => !file.startsWith('kotlin-stdlib-') && !file.startsWith('annotations-'))
      .reduce((acc, [_, bytes]) => acc + bytes, 0)
    return [name, [
      format(median(result.clean, timer), 0), format(median(result.incremental, timer), 0),
      format(median(result.cold, 'firstUseMs'), 1), format(jarBytes / 1024, 1),
      format((jarBytes + added) / 1048576),
    ], id === 'reflekt' ? 'selected' : '']
  })
  table('scale-table', 'Build and artifact size for ' + count + ' classes',
    [timer === 'wallMs' ? 'Gradle wall time' : 'Kotlin task', 'Clean ms', 'Edit ms', 'First use ms', 'App KiB', 'App + libs MiB'], rows)
  const built = group.reflekt.size
  $('scale-note').textContent = 'Reflekt links ' + built.providers + (built.providers === 1 ? ' provider' : ' providers') +
    ' into ' + built.directories + (built.directories === 1 ? ' directory.' : ' directories.') +
    ' A class lookup opens the matching file. Discovery across classes loads the rest.'
  share()
}

function method(data) {
  const list = el('ul')
  const sources = {api: 'One class and handles', dispatch: '32 handlers', scale: 'Build cost'}
  for (const [key, title] of Object.entries(sources)) {
    const run = data[key]
    const li = el('li')
    const link = el('a', title)
    link.href = 'https://github.com/Heapy/reflekt/actions/runs/' + run.run
    const commit = el('a', run.revision.slice(0, 7))
    commit.href = 'https://github.com/Heapy/reflekt/tree/' + run.revision
    li.append(link, ' · ', commit, ' · ' + run.date + ' · ' + run.cpu + ' · ' + run.java.split('"')[1])
    list.append(li)
  }
  $('runs').append(list)
}

function render(data) {
  const params = new URLSearchParams(location.search)
  for (const radio of document.querySelectorAll('fieldset input')) {
    if (radio.value === params.get(radio.name)) radio.checked = true
  }
  $('wall').checked = params.get('wall') === '1'
  const update = () => warmView(data)
  for (const id of ['workload', 'operation', 'metric']) $(id).addEventListener('change', update)
  for (const id of ['count', 'wall']) $(id).addEventListener('change', () => scale(data))
  update()
  scale(data)
  table('cold-table', 'Median startup times in milliseconds',
    ['Engine', 'First call ms', 'Process ms', 'Setup + call (32) ms', 'Process (32) ms'],
    engines.map(([id, name]) => [name, [data.api, data.dispatch].flatMap(run =>
      ['firstUseMs', 'wallMs'].map(key => format(median(run.cold[id], key), 1))), id === 'reflekt' ? 'selected' : '']))
  const handles = {
    direct: 'Direct constructor', typed: 'Reflekt typed factory', adapter: 'Reflekt KFunction',
    indexedLite: 'Reflekt + Lite', javaReflection: 'Java reflection', kotlinReflection: 'Full', reflectLite: 'Lite',
  }
  table('handles-table', 'Resolved constructor handles', ['Call site', 'Mean ns/op', '95% fork CI', 'B/op'],
    Object.entries(handles).map(([id, name]) => {
      const m = data.api.warm.handles[id]
      return [name, [format(m.ns), '± ' + format(m.forkCI95), format(m.bytes, 1)]]
    }))
  method(data)
  if (location.protocol === 'file:') {
    $('download').href = URL.createObjectURL(new Blob([JSON.stringify(data)], {type: 'application/json'}))
  }
  $('status').hidden = true
}

if (typeof measurements === 'undefined') {
  $('status').textContent = 'Unable to load the results. Use the GitHub Actions link below.'
} else render(measurements)
