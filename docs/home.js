const byId = id => document.getElementById(id)

function compare(api) {
  const full = api === 'full'
  const name = full ? 'Full' : 'Lite'
  const run = measurements.api
  const before = run.warm[api].invoke
  const after = run.warm['reflekt' + name].invoke
  const max = Math.max(before.ns, after.ns)
  byId('base').textContent = full ? 'kotlin-reflect' : 'kotlinx.reflect.lite'
  byId('added').textContent = name + ' + Reflekt'
  for (const [id, value] of [['before', before], ['after', after]]) {
    byId(id).textContent = value.ns.toFixed(2) + ' ns/op'
    byId('bar-' + id).style.width = value.ns / max * 100 + '%'
  }
  byId('allocation').textContent = Math.round(before.bytes) + ' → ' + Math.round(after.bytes) + ' B'
  byId('source').textContent = 'JMH · 3 JVM forks · mean · revision ' + run.revision.slice(0, 7)
  for (const button of document.querySelectorAll('[data-api]')) {
    button.setAttribute('aria-pressed', button.dataset.api === api)
  }
}

if (typeof measurements !== 'undefined') {
  compare('full')
  byId('api-choice').hidden = byId('comparison').hidden = false
  for (const button of document.querySelectorAll('[data-api]')) {
    button.addEventListener('click', () => compare(button.dataset.api))
  }
}

const examples = {
  standard: [byId('demo-note').textContent, '#constructors', 'Constructor guide', 'User(name=Ana, age=42)'],
  lite: ['With lite.set(true), keep the Lite constructor API. Reflekt recognizes the aliased import and uses the indexed constructor.', '#coverage', 'Lite adapter guide', 'User(name=Ana, age=42)'],
  registry: ['Enable dsl.set(true) to collect public singleton implementations from indexed modules. Each new handler joins the list on the next build.', '#objects', 'Discovery guide', 'Hello!'],
}
const copy = byId('copy')
const choices = document.querySelectorAll('[data-demo]')
for (const button of choices) {
  button.addEventListener('click', () => {
    const [note, href, label, output] = examples[button.dataset.demo]
    for (const choice of choices) {
      choice.setAttribute('aria-pressed', choice === button)
      byId(choice.dataset.demo).hidden = choice !== button
    }
    byId('demo-note').textContent = note
    byId('demo-link').href = href
    byId('demo-link').textContent = label + ' →'
    byId('output').textContent = output
    copy.textContent = 'Copy code'
  })
}

if (navigator.clipboard) {
  copy.hidden = false
  copy.addEventListener('click', async () => {
    const code = document.querySelector('.editor pre:not([hidden])')
    try {
      await navigator.clipboard.writeText(code.textContent)
      copy.textContent = 'Copied'
    } catch {
      window.getSelection().selectAllChildren(code)
      copy.textContent = 'Text selected'
    }
  })
}

function revealSnapshot() {
  if (location.hash === '#snapshot') byId('snapshot').open = true
}
window.addEventListener('hashchange', revealSnapshot)
revealSnapshot()
