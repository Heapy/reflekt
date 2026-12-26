const links = [...document.querySelectorAll('nav a[href^="#"]')]
const sections = links.map(link => document.querySelector(link.hash))
function highlightSection() {
  const end = window.innerHeight + scrollY >= document.documentElement.scrollHeight - 2
  const index = end ? links.length - 1 : Math.max(0, sections.findLastIndex(section => section.getBoundingClientRect().top <= 110))
  if (links[index].hasAttribute('aria-current')) return
  links.forEach(link => link.removeAttribute('aria-current'))
  links[index].setAttribute('aria-current', 'location')
}
window.addEventListener('scroll', highlightSection, {passive: true})
highlightSection()
