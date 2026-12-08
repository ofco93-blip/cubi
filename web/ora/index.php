<?php
// ora.machoalfacolombia.com: ver el carro (GWM Ora 5) desde cualquier navegador, sin el celular.
// Solo contraseña (pedido: si roban el celular hay que poder entrar igual). Lee el rastreador SinoTrack en SOLO LECTURA:
// entrar, última posición y recorrido. Nunca le manda nada que cambie el rastreador (ni cortar motor ni cambiar servidor).
// Lo privado (hash de la contraseña, usuario y clave de SinoTrack cifrados, llave, intentos) vive en ../privado, fuera de la web.
// La primera vez (sin contraseña) solo se puede configurar si existe ../privado/abrir-configuracion y tiene menos de 30 min.
declare(strict_types=1);
date_default_timezone_set('America/Bogota');
const PRIV = __DIR__ . '/../privado';
const SERVIDORES = ['246.sinotrack.com', '242.sinotrack.com', '245.sinotrack.com', '217.sinotrack.com', '101.sinotrack.com', 'www.sinotrack.com'];
const TIPOS = ['Proc_Login', 'Proc_LoginIMEI', 'Proc_LoginAnother'];
const VOLT_PRENDIDO = 13.3;   // batería de 12 V: andando 13,4–14 V; apagado 12,9–13,2 V (medido en este carro)

const ESTILO = <<<'C'
*{box-sizing:border-box}html,body{margin:0;height:100%;background:#070b18;color:#f5f7ff;font:16px/1.35 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
#mapa{position:fixed;inset:0}
.caja{border:1px solid rgba(255,255,255,.3);box-shadow:inset 0 1px 0 rgba(255,255,255,.45),0 10px 30px rgba(0,0,0,.45);background:linear-gradient(rgba(44,50,72,.86),rgba(16,21,40,.9));-webkit-backdrop-filter:blur(16px);backdrop-filter:blur(16px);border-radius:24px}
form.caja{max-width:380px;margin:12vh auto 0;padding:22px;display:grid;gap:14px}
h1{margin:0;font-size:24px}label{display:grid;gap:6px;font-size:14px;color:#c8d0e8}
input{font:inherit;color:#fff;background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.28);border-radius:14px;padding:12px}
button,.boton{font:inherit;font-weight:600;color:#4fc3ff;background:rgba(79,195,255,.12);border:1.5px solid #4fc3ff;border-radius:999px;padding:12px 16px;cursor:pointer;text-align:center;text-decoration:none}
.aviso{color:#ff7b72;margin:0}.gris{color:#9aa3bf;font-size:14px;margin:6px 0 0}
.hoja{position:fixed;left:10px;right:10px;bottom:12px;max-width:520px;margin:0 auto;padding:14px 16px;z-index:1000}
.fila{display:flex;align-items:center;gap:10px;justify-content:space-between;margin-bottom:8px}.fila b{font-size:22px}
.enlace{color:#9aa3bf;font-size:14px}
.chip{padding:7px 12px;border-radius:999px;border:1px solid rgba(255,255,255,.3);font-weight:600;font-size:14px}
.chip.verde{color:#30d158;border-color:rgba(48,209,88,.6);background:rgba(48,209,88,.1)}.chip.naranja{color:#ff9f43;border-color:rgba(255,159,67,.6);background:rgba(255,159,67,.1)}
.redondo{width:40px;height:40px;padding:0;display:grid;place-items:center;color:#f5f7ff;border-color:rgba(255,255,255,.3);background:rgba(255,255,255,.05)}
.redondo svg{width:22px;height:22px;fill:none;stroke:currentColor;stroke-width:1.7;stroke-linecap:round}
.botones{display:grid;grid-template-columns:1fr 1fr;gap:8px;margin-top:10px}
.carro{width:28px;height:28px;border-radius:50%;background:#4fc3ff;border:3px solid #fff;box-shadow:0 0 0 8px rgba(79,195,255,.25),0 0 16px #4fc3ff}
.leaflet-control-attribution{background:rgba(0,0,0,.4)!important;color:#889!important}.leaflet-control-attribution a{color:#aab!important}
C;

// prueba por consola (php index.php): los mismos valores que la autoprueba de SinoTrack.java
if (PHP_SAPI === 'cli') {
    $t = token('Proc_Login', datos("u's", 'p'), 7);
    appId('246.sinotrack.com') === 'MjQ2LnNpbm90cmFjay5jb20v' || exit("appId mal\n");
    $t === 'UHJvY19Mb2dpbhFOJ3UnJ3MnLE4ncCcRERs3' || exit("token mal\n");
    md5('1700000000000' . '12345' . 'u' . appId('246.sinotrack.com') . $t) === '248d66966cb7ec7c83f9b9f2f4774731' || exit("firma mal\n");
    exit("ok\n");
}
header('X-Robots-Tag: noindex, nofollow');
header('X-LiteSpeed-Cache-Control: no-cache');
header('Cache-Control: no-store');
header('X-Frame-Options: DENY');
header('X-Content-Type-Options: nosniff');
header('Referrer-Policy: no-referrer');
session_set_cookie_params(['lifetime' => 0, 'path' => '/', 'secure' => true, 'httponly' => true, 'samesite' => 'Strict']);
session_name('ora');
session_start();

// ---------- lo privado ----------
function leer(string $f, $def = null) { $p = PRIV . "/$f"; return is_file($p) ? json_decode((string)file_get_contents($p), true) : $def; }
function guardar(string $f, $v): void { $p = PRIV . "/$f"; file_put_contents("$p.tmp", json_encode($v), LOCK_EX); chmod("$p.tmp", 0600); rename("$p.tmp", $p); }
function llave(): string {
    $p = PRIV . '/llave';
    if (!is_file($p)) { file_put_contents($p, random_bytes(32)); chmod($p, 0600); }
    return (string)file_get_contents($p);
}
function cifrar(string $s): string { $n = random_bytes(SODIUM_CRYPTO_SECRETBOX_NONCEBYTES); return base64_encode($n . sodium_crypto_secretbox($s, $n, llave())); }
function descifrar(string $c): string { $b = base64_decode($c); $r = sodium_crypto_secretbox_open(substr($b, SODIUM_CRYPTO_SECRETBOX_NONCEBYTES), substr($b, 0, SODIUM_CRYPTO_SECRETBOX_NONCEBYTES), llave()); return $r === false ? '' : $r; }
$conf = leer('config.json', []);

// ---------- intentos: cada fallo hace esperar más (sin bloquear del todo: en una emergencia siempre se puede entrar) ----------
function ip(): string { return $_SERVER['HTTP_CF_CONNECTING_IP'] ?? $_SERVER['REMOTE_ADDR'] ?? '?'; }
function espera(): int {   // segundos que faltan para poder intentar otra vez
    $t = leer('intentos.json', []); $ahora = time(); $peor = 0;
    foreach ([ip(), '*'] as $k) {   // por IP y en total (por si cambian de IP)
        $x = $t[$k] ?? null; if (!$x) continue;
        $libre = 3; $n = $x['n'] - ($k === '*' ? 10 : $libre);   // en total se aguantan más fallos antes de esperar
        if ($n > 0) $peor = max($peor, $x['t'] + min(2 ** $n, 600) - $ahora);
    }
    return max(0, $peor);
}
function fallo(): void { $t = leer('intentos.json', []); foreach ([ip(), '*'] as $k) { $n = ($t[$k]['n'] ?? 0) + 1; $t[$k] = ['n' => $n, 't' => time()]; } guardar('intentos.json', $t); }
function acierto(): void { $t = leer('intentos.json', []); unset($t[ip()], $t['*']); guardar('intentos.json', $t); }

// ---------- SinoTrack (la misma API que su página web; igual a SinoTrack.java de la app) ----------
function appId(string $s): string { $s = strtolower(str_replace('https://', '', $s)); while (strlen($s) % 3) $s .= '/'; return base64_encode($s); }
function datos(string ...$v): string { return implode(',', array_map(fn($x) => "N'" . str_replace("'", "''", $x) . "'", $v)); }
function token(string $orden, string $datos, ?int $digito = null): string { $s = $orden . "\x11" . $datos . "\x11\x11\x1b"; while (strlen($s) % 3) $s .= (string)($digito ?? random_int(0, 9)); return base64_encode($s); }
$pag = [1, 1];
function pedir(string $servidor, string $usuario, string $orden, string $datos): ?array {
    global $pag;
    $ts = (string)(int)(microtime(true) * 1000); $rnd = (string)random_int(1, 99999999999999);
    $id = appId($servidor); $tk = token($orden, $datos);
    $cuerpo = http_build_query(['strAppID' => $id, 'strUser' => $usuario, 'nTimeStamp' => $ts, 'strRandom' => $rnd, 'strSign' => md5($ts . $rnd . $usuario . $id . $tk), 'strToken' => $tk]);
    $c = curl_init("https://$servidor/APP/AppJson.asp");
    $galleta = is_file(PRIV . '/sino_galleta') ? (string)file_get_contents(PRIV . '/sino_galleta') : '';
    curl_setopt_array($c, [CURLOPT_POST => true, CURLOPT_POSTFIELDS => $cuerpo, CURLOPT_RETURNTRANSFER => true, CURLOPT_HEADER => true, CURLOPT_CONNECTTIMEOUT => 8, CURLOPT_TIMEOUT => 15,
        CURLOPT_HTTPHEADER => array_filter(['Content-Type: application/x-www-form-urlencoded; charset=UTF-8', $galleta ? "Cookie: $galleta" : null])]);
    $r = curl_exec($c); $cod = curl_getinfo($c, CURLINFO_HTTP_CODE); $hl = curl_getinfo($c, CURLINFO_HEADER_SIZE); curl_close($c);
    if ($r === false || $cod !== 200) return null;
    if (preg_match_all('/^Set-Cookie:\s*([^;\r\n]+)/mi', substr($r, 0, $hl), $m)) { file_put_contents(PRIV . '/sino_galleta', implode('; ', $m[1])); chmod(PRIV . '/sino_galleta', 0600); }
    $j = json_decode(trim(substr($r, $hl)), true);
    if (!is_array($j)) return null;
    $ok = (string)($j['m_isResultOk'] ?? 'false'); if (strcasecmp($ok, 'true') && $ok !== '1') return null;
    $pag = [(int)($j['m_nAbsolutePage'] ?? 1), (int)($j['m_nPageCount'] ?? 1)];
    $l = [];
    foreach (($j['m_arrRecord'] ?? []) as $f) { $o = []; foreach (($j['m_arrField'] ?? []) as $i => $k) $o[$k] = $f[$i] ?? null; $l[] = $o; }
    return $l;
}
function primeroOk(array $o): bool { $v = reset($o); return !is_numeric($v) || (float)$v >= 0; }
// entra probando servidores y tipos (primero el que sirvió antes); guarda el que sirve. null = bien; si no, el error.
function entrar(string $u, string $p, bool $todo = true): ?string {
    global $conf;
    $s0 = $conf['sino']['servidor'] ?? SERVIDORES[0]; $t0 = $conf['sino']['tipo'] ?? TIPOS[0];
    $ss = $todo ? array_unique(array_merge([$s0], SERVIDORES)) : [$s0]; $ts = $todo ? array_unique(array_merge([$t0], TIPOS)) : [$t0];
    foreach ($ss as $s) foreach ($ts as $t) foreach ([$u, ''] as $su) {
        $r = pedir($s, $su, $t, datos(substr($u, 0, 23), substr($p, 0, 23)));
        if ($r && primeroOk($r[0])) { $conf['sino']['servidor'] = $s; $conf['sino']['tipo'] = $t; if (isset($conf['hash'])) guardar('config.json', $conf); return null; }
    }
    return 'No pude entrar al rastreador: revisa el usuario y la clave de SinoTrack.';
}
function grados(float $v, float $tope): float { return abs($v) > $tope ? $v / 1e6 : $v; }
function num($v): ?float { return is_numeric(trim((string)$v)) ? (float)trim((string)$v) : null; }
function voltaje(?string $o): ?float { return preg_match('/Voltages=([\d.]+)/', (string)$o, $m) ? (float)$m[1] : null; }
function sinoPedir(string $orden, string $datos): ?array {   // con la sesión que haya; si falla, vuelve a entrar una vez
    global $conf;
    $u = descifrar($conf['sino']['u'] ?? ''); $s = $conf['sino']['servidor'] ?? SERVIDORES[0];
    $r = pedir($s, $u, $orden, $datos);
    if ($r === null || !$r) { if (entrar($u, descifrar($conf['sino']['p'] ?? ''), false) !== null) return null; $r = pedir($conf['sino']['servidor'], $u, $orden, $datos); }
    return $r;
}
function ultima(): ?array {
    global $conf;
    $r = sinoPedir('Proc_GetLastPosition', datos(descifrar($conf['sino']['u'] ?? '')));
    if (!$r) return null;
    $f = $r[0]; $t = num($f['nTime'] ?? null) ?? 0; $t = $t > 1e12 ? $t / 1000 : $t;
    $la = grados(num($f['dbLat'] ?? null) ?? 0, 90); $lo = grados(num($f['dbLon'] ?? null) ?? 0, 180);
    if (!$la && !$lo) return null;
    $vel = (int)round(num($f['nSpeed'] ?? null) ?? 0); $volt = voltaje($f['strOther'] ?? ''); $pk = num($f['nParkTime'] ?? null) ?? 0;
    $desde = null;   // desde cuándo está parqueado (igual que la app: nParkTime grande = hora; chico = segundos parado)
    if ($vel <= 3 && $pk > 0) { $d = $pk > 1e12 ? $pk / 1000 : ($pk > 1e9 ? $pk : $t - $pk); if ($d > 946684800 && $d < time() + 60) $desde = (int)$d; }
    return ['equipo' => (string)($f['strTEID'] ?? ''), 't' => (int)$t, 'la' => $la, 'lo' => $lo, 'rumbo' => (int)(num($f['nDirection'] ?? null) ?? 0), 'vel' => $vel,
        'volt' => $volt, 'prendido' => $vel > 3 ? true : ($volt === null ? null : $volt >= VOLT_PRENDIDO), 'desde' => $desde];
}
function recorrido(string $equipo, int $desde, int $hasta): array {
    global $pag;
    $d = datos($equipo, (string)$desde, (string)$hasta, '100000');
    $r = sinoPedir('Proc_GetTrack', $d); if (!$r) return [];
    for ($v = 0; $pag[1] > $pag[0] && $v < 100; $v++) { $m = sinoPedir('Proc_GetTrack', $d); if (!$m) break; $r = array_merge($r, $m); }
    $l = [];
    foreach ($r as $f) { $la = grados(num($f['dbLat'] ?? null) ?? 0, 90); $lo = grados(num($f['dbLon'] ?? null) ?? 0, 180); if ($la || $lo) $l[] = [$la, $lo, (int)(num($f['nTime'] ?? null) ?? 0)]; }
    usort($l, fn($a, $b) => $a[2] <=> $b[2]);
    return $l;
}
function km(array $l): float { $m = 0; for ($i = 1; $i < count($l); $i++) { $d = metros($l[$i - 1], $l[$i]); if ($d < 5000) $m += $d; } return $m / 1000; }
function metros(array $a, array $b): float { $r = 6371000; $p = deg2rad($b[0] - $a[0]); $q = deg2rad($b[1] - $a[1]); $h = sin($p / 2) ** 2 + cos(deg2rad($a[0])) * cos(deg2rad($b[0])) * sin($q / 2) ** 2; return 2 * $r * asin(min(1, sqrt($h))); }

// ---------- rutas ----------
$a = $_GET['a'] ?? '';
$mensaje = '';
function csrf(): string { return $_SESSION['csrf'] ??= bin2hex(random_bytes(16)); }
function csrfOk(): bool { return hash_equals($_SESSION['csrf'] ?? '', (string)($_POST['csrf'] ?? '')); }

if (!isset($conf['hash'])) {   // primera vez: configurar (solo con la ventana abierta desde el servidor)
    $ab = PRIV . '/abrir-configuracion';
    $abierta = is_file($ab) && time() - filemtime($ab) < 1800;
    if ($abierta && $_SERVER['REQUEST_METHOD'] === 'POST' && csrfOk()) {
        $c1 = (string)($_POST['clave'] ?? ''); $c2 = (string)($_POST['clave2'] ?? ''); $su = trim((string)($_POST['su'] ?? '')); $sp = (string)($_POST['sp'] ?? '');
        if (mb_strlen($c1) < 12) $mensaje = 'La contraseña debe tener al menos 12 caracteres.';
        elseif ($c1 !== $c2) $mensaje = 'Las dos contraseñas no son iguales.';
        elseif ($su === '' || $sp === '') $mensaje = 'Falta el usuario o la clave de SinoTrack.';
        elseif (($e = entrar($su, $sp)) !== null) $mensaje = $e;
        else {
            $conf = ['hash' => password_hash($c1, PASSWORD_DEFAULT), 'sino' => ['u' => cifrar($su), 'p' => cifrar($sp), 'servidor' => $conf['sino']['servidor'] ?? SERVIDORES[0], 'tipo' => $conf['sino']['tipo'] ?? TIPOS[0]]];
            guardar('config.json', $conf); @unlink($ab);
            session_regenerate_id(true); $_SESSION['ok'] = true; header('Location: ./'); exit;
        }
    }
    pagina('Configurar', $abierta ? formConfig($mensaje) : '<p>Esta página todavía no está configurada.</p>');
    exit;
}
if ($a === 'salir') { $_SESSION = []; session_destroy(); header('Location: ./'); exit; }
if (empty($_SESSION['ok'])) {
    if ($_SERVER['REQUEST_METHOD'] === 'POST' && csrfOk()) {
        if (($w = espera()) > 0) $mensaje = "Espera $w segundos antes de intentar otra vez.";
        elseif (password_verify((string)($_POST['clave'] ?? ''), $conf['hash'])) { acierto(); session_regenerate_id(true); $_SESSION['ok'] = true; header('Location: ./'); exit; }
        else { fallo(); sleep(1); $mensaje = 'Contraseña equivocada.'; }
    }
    pagina('Entrar', formEntrar($mensaje));
    exit;
}
if ($a === 'pos' || $a === 'hoy') {   // los datos (JSON) para el mapa
    header('Content-Type: application/json; charset=utf-8'); header('Cache-Control: no-store');
    $p = ultima();
    if (!$p) { echo json_encode(['error' => 'El rastreador no respondió. Intenta otra vez en un momento.']); exit; }
    $out = $p; unset($out['equipo']);
    if ($a === 'hoy') { $l = recorrido($p['equipo'], strtotime('today'), time()); $out['puntos'] = array_map(fn($x) => [$x[0], $x[1]], $l); $out['km'] = round(km($l), 1); }
    echo json_encode($out); exit;
}
pagina('Mi carro', mapa());

// ---------- lo que se ve ----------
function e(string $s): string { return htmlspecialchars($s, ENT_QUOTES, 'UTF-8'); }
function formEntrar(string $m): string {
    return '<form method="post" class="caja"><h1>Mi carro</h1>' . ($m ? '<p class="aviso">' . e($m) . '</p>' : '')
        . '<input type="hidden" name="csrf" value="' . csrf() . '"><label>Contraseña<input type="password" name="clave" autocomplete="current-password" autofocus required></label>'
        . '<button>Entrar</button></form>';
}
function formConfig(string $m): string {
    return '<form method="post" class="caja"><h1>Configurar</h1><p class="gris">Una sola vez. La contraseña de entrada se guarda cifrada (hash) y la de SinoTrack cifrada en el servidor.</p>'
        . ($m ? '<p class="aviso">' . e($m) . '</p>' : '') . '<input type="hidden" name="csrf" value="' . csrf() . '">'
        . '<label>Contraseña para entrar (12 caracteres o más)<input type="password" name="clave" autocomplete="new-password" required minlength="12"></label>'
        . '<label>Repítela<input type="password" name="clave2" autocomplete="new-password" required minlength="12"></label>'
        . '<label>Usuario de SinoTrack<input name="su" autocomplete="off" required></label>'
        . '<label>Clave de SinoTrack<input type="password" name="sp" autocomplete="off" required></label><button>Guardar</button></form>';
}
function mapa(): string {
    return <<<'H'
<div id="mapa"></div>
<div class="hoja caja">
  <div class="fila"><b id="titulo">Mi carro</b><a class="enlace" href="?a=salir">Salir</a></div>
  <div class="fila"><span id="estado" class="chip">Buscando el carro…</span><button id="act" class="redondo" title="Actualizar" aria-label="Actualizar">
    <svg viewBox="0 0 24 24"><path d="M9,12a3,3 0 1,0 6,0a3,3 0 1,0 -6,0 M5.5,6.5A9,9 0 0,1 18.5,6.5 M18.5,17.5A9,9 0 0,1 5.5,17.5"/></svg></button></div>
  <p id="detalle" class="gris"></p>
  <div class="botones"><button id="hoy">Recorrido de hoy</button><a id="gmaps" class="boton" target="_blank" rel="noopener">Abrir en Google Maps</a></div>
</div>
<script>
const m = L.map('mapa', { zoomControl: false }).setView([4.6, -74.1], 12);
L.tileLayer('https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png', { maxZoom: 19, attribution: '© OpenStreetMap © CARTO' }).addTo(m);
let pin = null, linea = null;
const hora = t => new Date(t * 1000).toLocaleTimeString('es-CO', { hour: 'numeric', minute: '2-digit' });
const hace = t => { const s = Math.max(0, Date.now() / 1000 - t); return s < 90 ? 'hace un momento' : s < 3600 ? 'hace ' + Math.round(s / 60) + ' min' : s < 86400 ? 'hace ' + Math.round(s / 3600) + ' h' : 'hace ' + Math.round(s / 86400) + ' días'; };
async function cargar(conHoy) {
  $('estado').textContent = 'Preguntando al rastreador…';
  try {
    const r = await (await fetch('?a=' + (conHoy ? 'hoy' : 'pos'), { cache: 'no-store' })).json();
    if (r.error) { $('estado').textContent = r.error; $('estado').className = 'chip'; return; }
    const ll = [r.la, r.lo];
    if (!pin) pin = L.marker(ll, { icon: L.divIcon({ className: '', html: '<div class="carro"></div>', iconSize: [28, 28] }) }).addTo(m); else pin.setLatLng(ll);
    const anda = r.vel > 3;
    $('estado').textContent = anda ? 'En movimiento ' + r.vel + ' km/h' : (r.prendido ? 'Encendido · quieto' : r.prendido === false ? 'Apagado · parqueado' : 'Parqueado') + (r.desde ? ' desde las ' + hora(r.desde) : '');
    $('estado').className = 'chip ' + (anda || r.prendido ? 'verde' : 'naranja');
    $('detalle').textContent = 'Último reporte del rastreador ' + hace(r.t) + ' (' + hora(r.t) + ')' + (r.volt ? ' · batería de 12 V: ' + r.volt.toFixed(1) + ' V' : '') + (r.km !== undefined ? ' · hoy ' + String(r.km).replace('.', ',') + ' km' : '');
    $('gmaps').href = 'https://www.google.com/maps/search/?api=1&query=' + r.la + ',' + r.lo;
    if (conHoy && r.puntos) {
      if (linea) linea.remove();
      if (r.puntos.length > 1) { linea = L.polyline(r.puntos, { color: '#4fc3ff', weight: 5 }).addTo(m); m.fitBounds(linea.getBounds(), { padding: [40, 40] }); }
      else $('detalle').textContent += ' · hoy no se ha movido';
    } else m.setView(ll, 16);
  } catch (e) { $('estado').textContent = 'Sin conexión con el servidor.'; }
}
const $ = id => document.getElementById(id);
$('act').onclick = () => cargar(false);
$('hoy').onclick = () => cargar(true);
cargar(false);
setInterval(() => { if (!document.hidden) cargar(false); }, 60000);
</script>
H;
}
function pagina(string $titulo, string $cuerpo): void {
    header("Content-Security-Policy: default-src 'self'; script-src 'self' 'unsafe-inline' https://unpkg.com; style-src 'self' 'unsafe-inline' https://unpkg.com; img-src 'self' data: https://*.basemaps.cartocdn.com; connect-src 'self'; form-action 'self'; frame-ancestors 'none'");
    echo '<!DOCTYPE html><html lang="es"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="robots" content="noindex,nofollow">'
        . '<title>' . e($titulo) . '</title><link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css" integrity="sha256-p4NxAoJBhIIN+hmNHrzRCf9tD/miZyoHS5obTRR9BMY=" crossorigin="">'
        . '<script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js" integrity="sha256-20nQCchB9co0qIjJZRGuk2/Z9VM+kNiyxNV1lvTlZBo=" crossorigin=""></script><style>' . ESTILO . '</style></head><body>' . $cuerpo . '</body></html>';
}
