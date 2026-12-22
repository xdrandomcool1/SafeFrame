// Runs before the first paint: motion is opt-in (scripts on, no reduced-motion preference).
if (!window.matchMedia('(prefers-reduced-motion: reduce)').matches) document.documentElement.classList.add('motion');
