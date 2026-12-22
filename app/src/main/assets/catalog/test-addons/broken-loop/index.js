// C5 test: loads fine, then blocks its thread forever.
setTimeout(() => { let x = 0; for (;;) { x++; } }, 500);
