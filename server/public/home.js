'use strict';

const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)');
const carousel = document.querySelector('.carousel');
if (carousel) {
  const controls = document.querySelector('.carousel-controls');
  const [back, next] = controls.querySelectorAll('button');
  const update = () => {
    const end = carousel.scrollWidth - carousel.clientWidth;
    controls.hidden = end < 2;
    back.disabled = carousel.scrollLeft < 2;
    next.disabled = carousel.scrollLeft >= end - 2;
  };
  const slide = (direction) => {
    const [first, second] = carousel.children;
    if (!second) return;
    const step = second.offsetLeft - first.offsetLeft;
    carousel.scrollBy({ left: direction * step,
      behavior: reducedMotion.matches ? 'instant' : 'smooth' });
  };
  back.addEventListener('click', () => slide(-1));
  next.addEventListener('click', () => slide(1));
  carousel.addEventListener('pointerdown', (event) => {
    if (event.pointerType === 'touch') carousel.classList.remove('is-wheeling');
  });
  carousel.addEventListener('wheel', (event) => {
    if (!event.cancelable || event.ctrlKey || event.shiftKey || !event.deltaY) return;
    event.preventDefault();
    const limit = carousel.scrollWidth - carousel.clientWidth;
    const delta = Math.abs(event.deltaX) > Math.abs(event.deltaY) ? event.deltaX : event.deltaY;
    const step = delta * (event.deltaMode === 1 ? 18 : event.deltaMode === 2 ? carousel.clientWidth : 1);
    const target = Math.max(0, Math.min(limit, carousel.scrollLeft + step));
    if (Math.abs(target - carousel.scrollLeft) < 1) return;
    carousel.classList.add('is-wheeling');
    carousel.scrollLeft = target;
  }, { passive: false });
  carousel.addEventListener('scroll', update, { passive: true });
  new ResizeObserver(update).observe(carousel);
  update();
}

let wheelTarget;
let wheelReset;
window.addEventListener('wheel', (event) => {
  if (reducedMotion.matches || !event.cancelable || event.ctrlKey || event.shiftKey || event.deltaX ||
      !(event.target instanceof Element) || event.target.closest('.carousel, textarea, select')) return;
  const step = event.deltaMode === 1 ? event.deltaY * 18 : event.deltaY;
  if (event.deltaMode !== 1 && (event.deltaMode !== 0 || Math.abs(step) < 80 || step % 20)) return;
  const max = document.documentElement.scrollHeight - window.innerHeight;
  event.preventDefault();
  wheelTarget = Math.max(0, Math.min(max, (wheelTarget ?? window.scrollY) + step));
  window.scrollTo({ top: wheelTarget, behavior: 'smooth' });
  clearTimeout(wheelReset);
  wheelReset = setTimeout(() => { wheelTarget = undefined; }, 330);
}, { passive: false });
