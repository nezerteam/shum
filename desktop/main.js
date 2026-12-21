// nefshum for Windows, macOS and Linux: a window with the web app,
// sound allowed to start on its own, media keys on the keyboard work.
const { app, BrowserWindow, globalShortcut, shell } = require('electron');
const path = require('path');

const APP_URL = 'https://nezerteam.github.io/shum/';
app.commandLine.appendSwitch('autoplay-policy', 'no-user-gesture-required');

let win = null;

function createWindow() {
  win = new BrowserWindow({
    width: 1280,
    height: 820,
    minWidth: 360,
    minHeight: 640,
    title: 'nefshum',
    backgroundColor: '#08090b',
    autoHideMenuBar: true,
    icon: path.join(__dirname, 'icon.png'),
    webPreferences: { backgroundThrottling: false }   // keep playing when minimized
  });
  win.webContents.setUserAgent(win.webContents.getUserAgent() + ' nefshum-desktop');
  win.loadURL(APP_URL);

  // links to SoundCloud and other sites open in the normal browser
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (!url.startsWith(APP_URL)) { shell.openExternal(url); return { action: 'deny' }; }
    return { action: 'allow' };
  });
  win.webContents.on('will-navigate', (e, url) => {
    if (!url.startsWith(APP_URL)) { e.preventDefault(); shell.openExternal(url); }
  });
  win.on('closed', () => { win = null; });
}

function command(name) {
  if (!win) return;
  win.webContents
    .executeJavaScript(`window.nef && window.nef.${name} && window.nef.${name}()`)
    .catch(() => {});
}

if (!app.requestSingleInstanceLock()) {
  app.quit();
} else {
  app.on('second-instance', () => {
    if (win) { if (win.isMinimized()) win.restore(); win.focus(); }
  });

  app.whenReady().then(() => {
    createWindow();
    // keyboard media keys: previous / play-pause / next
    try {
      globalShortcut.register('MediaPlayPause', () => command('toggle'));
      globalShortcut.register('MediaNextTrack', () => command('next'));
      globalShortcut.register('MediaPreviousTrack', () => command('prev'));
    } catch (e) { /* some systems reserve these keys */ }

    app.on('activate', () => { if (BrowserWindow.getAllWindows().length === 0) createWindow(); });
  });

  app.on('will-quit', () => globalShortcut.unregisterAll());
  app.on('window-all-closed', () => { if (process.platform !== 'darwin') app.quit(); });
}
