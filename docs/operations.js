const form = document.querySelector('form')
const query = document.querySelector('#query')
const api = document.querySelector('#api')
const count = document.querySelector('output')
const rows = [...document.querySelectorAll('tbody tr')]
function filterRows() {
  const pattern = query.value.trim().toLowerCase()
  let total = 0
  for (const row of rows) {
    row.hidden = (api.value && row.cells[0].textContent !== api.value) ||
      !row.cells[1].textContent.toLowerCase().includes(pattern)
    if (!row.hidden) total++
  }
  count.textContent = total + (total === 1 ? ' signature' : ' signatures')
}
form.addEventListener('input', filterRows)
form.addEventListener('submit', event => event.preventDefault())
form.hidden = false
filterRows()
