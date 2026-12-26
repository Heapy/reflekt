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

const copy = byId('copy')
const choices = document.querySelectorAll('[data-demo]')
for (const button of choices) {
  button.addEventListener('click', () => {
    const registry = button.dataset.demo === 'registry'
    const lite = button.dataset.demo === 'lite'
    for (const choice of choices) {
      choice.setAttribute('aria-pressed', choice === button)
      byId(choice.dataset.demo).hidden = choice !== button
    }
    byId('versions').hidden = byId('counter').hidden = registry
    byId('handlers').hidden = !registry
    byId('lite-import').hidden = !lite
    byId('conversion').textContent = lite ? 'asLite' : 'kotlin'
    byId('file-title').textContent = registry ? 'Main.kt · with discovery' : 'Main.kt · unchanged before and after'
    byId('output').textContent = registry ? '[audit, echo]' : '42'
    copy.textContent = 'Copy code'
  })
}

if (navigator.clipboard) {
  copy.hidden = false
  copy.addEventListener('click', async () => {
    const code = document.querySelector('.editor pre:not([hidden])')
    try {
      await navigator.clipboard.writeText(code.innerText)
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
