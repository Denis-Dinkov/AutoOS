// Browser stand-in for the native side (ELM327, DiPlay, Wi-Fi, BT). The native launcher
// will emit the same events with the same shapes, so app.js is the UI spec.
'use strict';
const sim = (() => {
  const handlers = {};
  const emit = (name, data) => (handlers[name] || []).forEach(f => f(data));
  const on = (name, f) => (handlers[name] ||= []).push(f);
  const later = (ms, f) => setTimeout(f, ms);

  let subscribed = [];
  let dtc = ['P0401'];
  const wifi = { current: null, networks: [
    { ssid: 'iPhone', level: 4, secure: true, hotspot: true },
    { ssid: 'Дом_5G', level: 3, secure: true },
    { ssid: 'Офис', level: 2, secure: true },
    { ssid: 'Guest', level: 1, secure: false },
  ] };
  const bt = { scanning: false,
    paired: [{ addr: '00:1D:A5:68:98:8B', name: 'OBDII', type: 'obd', state: 'connected' }],
    found: [] };

  // Slow K-line pace (~1 frame/s) and a gentle "driving" curve.
  const t0 = Date.now();
  function sample(id) {
    const t = (Date.now() - t0) / 1000;
    const drive = (Math.sin(t / 6) + 1) / 2;           // 0..1
    const n = () => (Math.random() - 0.5);
    switch (id) {
      case 'coolant': return 88 + Math.sin(t / 30) * 2 + n() * 0.4;
      case 'battery': return 14.0 + n() * 0.2;
      case 'boost': return Math.max(0, 0.05 + drive * 1.1 + n() * 0.05);
      case 'iat': return 27 + drive * 6 + n();
      case 'rpm': return 800 + drive * 2400 + n() * 60;
      case 'load': return 18 + drive * 60 + n() * 4;
      case 'maf': return 12 + drive * 95 + n() * 3;
      case 'speed': return 30 + drive * 70;
      case 'runtime': return t + 754;
    }
    return null;
  }
  setInterval(() => {
    if (!subscribed.length) return;
    const out = {};
    for (const id of subscribed) out[id] = sample(id);
    emit('obd', out);
  }, 900);

  later(300, () => emit('obdStatus', { state: 'connecting' }));
  later(1600, () => {
    emit('obdStatus', { state: 'connected', protocol: 'ISO 14230-4 KWP' });
    emit('supported', ['coolant', 'battery', 'boost', 'iat', 'rpm', 'load', 'maf', 'speed', 'runtime']); // no 'pedal'
    emit('dtc', dtc.slice());
  });
  later(2400, () => emit('carplay', { connected: true, mode: 'Wi-Fi', mapActive: true }));
  later(200, () => { emit('wifi', structuredClone(wifi)); emit('bt', structuredClone(bt)); emit('net', { state: 'off' }); });

  return {
    native: false, on,
    apps: () => [
      ['com.shihab.diplay', 'DiPlay', '#ef4444'], ['com.waze', 'Waze', '#38bdf8'],
      ['com.google.android.apps.maps', 'Maps', '#22c55e'], ['com.spotify.music', 'Spotify', '#16a34a'],
      ['com.google.android.youtube', 'YouTube', '#dc2626'], ['com.android.chrome', 'Chrome', '#f59e0b'],
      ['com.ovz.carscanner', 'Car Scanner', '#14b8a6'], ['com.android.documentsui', 'Файлове', '#64748b'],
      ['com.android.settings', 'Системни', '#475569'],
    ].map(([pkg, label, color]) => ({ pkg, label, color })),
    launch: pkg => emit('toast', `Стартиране на ${pkg}`),
    openCarPlay: () => later(1300, () => emit('toast', 'CarPlay е отворен')),
    reconnectCarPlay: () => {
      emit('carplay', { connected: false, busy: true, mode: 'Wi-Fi', mapActive: false });
      later(1500, () => emit('carplay', { connected: true, mode: 'Wi-Fi', mapActive: true }));
    },
    obdSubscribe: ids => { subscribed = ids; },
    readDtc: () => later(700, () => emit('dtc', dtc.slice())),
    clearDtc: () => later(900, () => { dtc = []; emit('dtc', []); emit('toast', 'Грешките са изтрити'); }),
    wifiScan: () => later(1200, () => emit('wifi', structuredClone(wifi))),
    wifiConnect: ssid => later(1500, () => { wifi.current = ssid; emit('wifi', structuredClone(wifi));
      if (ssid === 'iPhone') emit('net', { state: 'on', via: 'Wi-Fi hotspot на iPhone' }); }),
    btScan: () => {
      bt.scanning = true; emit('bt', structuredClone(bt));
      later(2200, () => { bt.scanning = false;
        bt.found = [{ addr: 'F0:99:B6:11:22:33', name: 'iPhone', type: 'phone' }, { addr: '5C:FB:7C:44:55:66', name: 'BT колонка', type: 'audio' }];
        emit('bt', structuredClone(bt)); });
    },
    btPair: addr => {
      const d = bt.found.find(x => x.addr === addr); if (!d) return;
      d.state = 'pairing'; emit('bt', structuredClone(bt));
      later(1800, () => { bt.found = bt.found.filter(x => x !== d); bt.paired.push({ ...d, state: 'paired' }); emit('bt', structuredClone(bt)); emit('toast', `Сдвоено: ${d.name}`); });
    },
    phoneInternet: () => sim.wifiConnect('iPhone'),
    setMapRect: () => {}, setDim: () => {},
  };
})();
