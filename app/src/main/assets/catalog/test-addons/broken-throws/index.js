// C5 test: throws at load time.
Modulo.UI.showToast('broken-throws: about to throw');
throw new Error('intentional failure while loading');
