// Apply the saved theme and language before first paint so the page does not flash. A file, not an
// inline script, so the Content-Security-Policy can allow scripts from 'self' only.
try {
  var t = localStorage.getItem('theme')
  if (t === 'light' || t === 'dark') document.documentElement.dataset.theme = t
  if (localStorage.getItem('locale') === 'hu') document.documentElement.lang = 'hu'
} catch (e) {
  // Storage can be blocked; the system theme then applies.
}
