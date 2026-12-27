/*
 * Smart Cooler WebView color input adapter.
 * Replaces native <input type="color"> dialogs with offline iro.js.
 * Only installed by MainActivity on the verified Smart Cooler page.
 */
(function () {
  'use strict';

  if (window.__smartCoolerColorPickerInstalled) return;
  if (!window.iro || typeof window.iro.ColorPicker !== 'function') return;
  window.__smartCoolerColorPickerInstalled = true;

  var theme = window.__smartCoolerColorPickerTheme || {};
  var overlay = null;
  var selectedInput = null;
  var currentPicker = null;
  var pendingHex = null;
  var lastSentHex = null;
  var lastSentAt = 0;
  var pendingTimer = null;
  var resizeListener = null;
  var lastPickerWidth = 0;
  var MIN_INTERVAL_MS = 70; // ~14 changes/s, avoiding a burst of ESP32 HTTP calls.

  function flushChange() {
    if (pendingTimer !== null) {
      clearTimeout(pendingTimer);
      pendingTimer = null;
    }
    if (!selectedInput || !selectedInput.isConnected || !pendingHex) {
      pendingHex = null;
      return;
    }
    var hex = pendingHex;
    pendingHex = null;
    if (hex === lastSentHex) return;
    selectedInput.value = hex;
    lastSentHex = selectedInput.value;
    lastSentAt = Date.now();
    // The firmware may listen to input, change, or both. Keep existing handlers.
    selectedInput.dispatchEvent(new Event('input', { bubbles: true }));
    selectedInput.dispatchEvent(new Event('change', { bubbles: true }));
  }

  function queueChange(hex) {
    if (!selectedInput || !selectedInput.isConnected) return;
    // Always update the actual HTML input immediately, even while throttled.
    selectedInput.value = hex;
    pendingHex = selectedInput.value;
    if (Date.now() - lastSentAt >= MIN_INTERVAL_MS) {
      flushChange();
    } else if (pendingTimer === null) {
      pendingTimer = setTimeout(flushChange,
        Math.max(1, MIN_INTERVAL_MS - (Date.now() - lastSentAt)));
    }
  }

  function closePicker() {
    if (!overlay) return false;
    flushChange();
    if (resizeListener) window.removeEventListener('resize', resizeListener);
    if (overlay.parentNode) overlay.parentNode.removeChild(overlay);
    overlay = null;
    selectedInput = null;
    currentPicker = null;
    resizeListener = null;
    lastPickerWidth = 0;
    pendingHex = null;
    lastSentHex = null;
    return true;
  }

  // Optional hook: Android Back can close the picker without leaving the page.
  window.__smartCoolerCloseColorPicker = closePicker;

  function colorInputFromEvent(event) {
    var nodes = event.composedPath ? event.composedPath() : [event.target];
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (!el || el.nodeType !== 1) continue;
      if (el.matches && el.matches('input[type="color"]')) return el;
      if (el.tagName === 'LABEL') {
        var controlled = el.control;
        if (controlled && controlled.matches('input[type="color"]')) return controlled;
      }
    }
    return null;
  }

  function openPicker(input) {
    if (input.disabled) return;
    closePicker();
    selectedInput = input;
    lastSentHex = input.value;
    lastSentAt = 0;

    // A shadow root isolates the picker UI from the firmware's CSS.
    overlay = document.createElement('div');
    overlay.id = 'smartcooler-iro-overlay';
    overlay.style.cssText = 'position:fixed;inset:0;z-index:2147483647;';
    var root = overlay.attachShadow({ mode: 'open' });
    var style = document.createElement('style');
    style.textContent = '\n' +
      ':host{all:initial;position:fixed;inset:0;z-index:2147483647;font-family:Arial,Roboto,sans-serif;color:' + (theme.text || '#ffffff') + ';}' +
      '*{box-sizing:border-box;}' +
      '.veil{position:absolute;inset:0;background:rgba(0,0,0,.72);display:flex;align-items:center;justify-content:center;padding:20px;}' +
      '.sheet{width:min(360px,100%);max-height:calc(100dvh - 36px);overflow-y:auto;border-radius:12px;border:1px solid ' + (theme.border || 'rgba(255,255,255,.125)') + ';background:' + (theme.panel || '#343A44') + ';box-shadow:0 18px 54px rgba(0,0,0,.5);padding:16px 18px 16px;}' +
      '.heading{display:flex;align-items:center;justify-content:space-between;gap:10px;font-size:17px;font-weight:600;margin-bottom:16px;}' +
      '.dismiss{color:' + (theme.text || '#ffffff') + ';border:0;background:transparent;font:inherit;font-size:26px;line-height:30px;min-width:36px;min-height:36px;cursor:pointer;}' +
      '.picker{display:flex;justify-content:center;align-items:center;min-height:220px;touch-action:none;}' +
      '.picker svg{max-width:100%;}' +
      '.swatch{width:27px;height:27px;border:1px solid ' + (theme.border || '#777777') + ';border-radius:7px;flex-shrink:0;}' +
      '.hint{text-align:center;font-size:12px;color:' + (theme.secondary || '#b2b2b2') + ';margin-top:10px;}' +
      '@media(max-height:540px){.sheet{padding:10px}.heading{margin-bottom:8px}.hint{margin-top:5px}}';
    root.appendChild(style);

    var veil = document.createElement('div');
    veil.className = 'veil';
    root.appendChild(veil);
    var sheet = document.createElement('div');
    sheet.className = 'sheet';
    sheet.setAttribute('role', 'dialog');
    sheet.setAttribute('aria-modal', 'true');
    sheet.setAttribute('aria-label', 'Choose color');
    veil.appendChild(sheet);

    var heading = document.createElement('div');
    heading.className = 'heading';
    heading.textContent = 'Choose color';
    sheet.appendChild(heading);
    var close = document.createElement('button');
    close.className = 'dismiss';
    close.type = 'button';
    close.textContent = '\u00d7';
    close.setAttribute('aria-label', 'Close color picker');
    heading.appendChild(close);

    var pickerContainer = document.createElement('div');
    pickerContainer.className = 'picker';
    sheet.appendChild(pickerContainer);

    function onVeilClick(e) {
      if (e.target === veil) closePicker();
    }
    veil.addEventListener('click', onVeilClick);
    close.addEventListener('click', closePicker);
    // Don't let the firmware receive picker interaction clicks.
    overlay.addEventListener('click', function (e) { e.stopPropagation(); });
    document.body.appendChild(overlay);

    function pickerWidth() {
      return Math.max(180, Math.min(280, window.innerWidth - 94,
        window.innerHeight < 640 ? window.innerHeight - 300 : 280));
    }
    lastPickerWidth = pickerWidth();
    try {
      currentPicker = new window.iro.ColorPicker(pickerContainer, {
        width: lastPickerWidth,
        color: input.value,
        borderWidth: 1,
        borderColor: theme.text || '#ffffff',
        layoutDirection: 'vertical',
        margin: 10,
        layout: [
          {
            component: window.iro.ui.Wheel,
            options: {
              wheelLightness: false
            }
          },
          {
            component: window.iro.ui.Slider,
            options: {
              sliderType: 'hue'
            }
          },
          {
            component: window.iro.ui.Slider,
            options: {
              sliderType: 'saturation'
            }
          },
          {
            component: window.iro.ui.Slider,
            options: {
              sliderType: 'value'
            }
          }
        ]
      });
      currentPicker.on('input:change', function (color) {
        queueChange(color.hexString);
      });
      currentPicker.on('input:end', function (color) {
        queueChange(color.hexString);
        flushChange();
      });
    } catch (err) {
      closePicker();
      console.warn('Smart Cooler color picker could not start', err);
      return;
    }
    resizeListener = function () {
      var width = pickerWidth();
      if (width !== lastPickerWidth && currentPicker) {
        lastPickerWidth = width;
        currentPicker.resize(width);
      }
    };
    window.addEventListener('resize', resizeListener);
  }

  // Capture before the browser performs the native input[type=color] action.
  // Delegation also supports color inputs added dynamically by the firmware.
  document.addEventListener('click', function (event) {
    if (overlay && event.composedPath && event.composedPath().indexOf(overlay) >= 0) return;
    var input = colorInputFromEvent(event);
    if (!input || input.disabled) return;
    event.preventDefault(); // Suppress the Chromium-native picker, preserve page handlers.
    openPicker(input);
  }, true);
})();
