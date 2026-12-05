/**
 * Sargam Web - Application Entry Point
 * Initializes data, Audius API, UI components, and player defaults.
 */

let deferredPrompt;

document.addEventListener('DOMContentLoaded', async () => {
  console.log('🎶 Sargam Web initialized with Audius Engine');

  // Initialize UI event listeners & static views
  UI.init();

  // Load live trending tracks from Audius API
  await UI.loadTrendingContent();
});

window.addEventListener('beforeinstallprompt', (e) => {
  // Prevent the mini-infobar from appearing on mobile
  e.preventDefault();
  // Stash the event so it can be triggered later.
  deferredPrompt = e;
  // Update UI notify the user they can install the PWA
  const installButton = document.getElementById('btn-install-pwa');
  if (installButton) {
    installButton.style.display = 'inline-flex';
    installButton.addEventListener('click', async () => {
      // Hide the app provided install promotion
      installButton.style.display = 'none';
      // Show the install prompt
      deferredPrompt.prompt();
      // Wait for the user to respond to the prompt
      const { outcome } = await deferredPrompt.userChoice;
      console.log(`User response to the install prompt: ${outcome}`);
      // We've used the prompt, and can't use it again, throw it away
      deferredPrompt = null;
    });
  }
});

window.addEventListener('appinstalled', () => {
  console.log('Sargam Web was installed as a PWA');
  const installButton = document.getElementById('btn-install-pwa');
  if (installButton) {
    installButton.style.display = 'none';
  }
});
