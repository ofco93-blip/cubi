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
*{box-sizing:border-box}html,body{margin:0;min-height:100%;color:#1d2124;font:16px/1.35 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;background:linear-gradient(180deg,#eef3f2 0%,#e4ecea 45%,#f3f5f5 100%) fixed}
.app{max-width:460px;margin:0 auto;padding:18px 18px 40px}
.card,form.caja{background:rgba(255,255,255,.85);border-radius:18px;padding:16px;margin-bottom:12px;box-shadow:0 1px 2px rgba(0,0,0,.04)}
form.caja{max-width:380px;margin:12vh auto 0;padding:22px;display:grid;gap:14px}
h1{margin:0;font-size:22px}label{display:grid;gap:6px;font-size:14px;color:#4a5256}
input{font:inherit;color:#1d2124;background:#f3f6f5;border:1px solid #d6dddc;border-radius:14px;padding:12px}
button,.boton{font:inherit;font-weight:600;color:#fff;background:#1d2124;border:0;border-radius:999px;padding:12px 16px;cursor:pointer;text-align:center;text-decoration:none}
.aviso{color:#d6413a;margin:0}.gris{color:#8a9296;font-size:14px;margin:6px 0 0}
.top{display:flex;align-items:center;justify-content:space-between}.top a{color:#6c7478;font-size:14px;text-decoration:none}
.lugar{display:flex;align-items:center;gap:8px;color:#4a5256;font-size:14.5px;margin:8px 0 18px}
.lugar i{width:20px;height:20px;border-radius:50%;background:#1d2124;color:#fff;font:700 12px/20px system-ui;text-align:center;font-style:normal;flex:none}
.cifras{display:flex;align-items:flex-end;gap:22px}
.cifra b{font-size:50px;font-weight:600;letter-spacing:-1px;line-height:1}
.cifra small{display:inline-block;margin-left:4px;font-size:15px;color:#4a5256;line-height:1.1}.cifra small em{display:block;font-style:normal;font-size:12px;color:#8a9296}
.barra{height:4px;border-radius:2px;background:#d6dddc;margin-top:10px;position:relative;overflow:hidden}
.barra i{position:absolute;inset:0 auto 0 0;width:0;border-radius:2px;background:#2fbf71;transition:width .6s}
.chip{margin-left:auto;align-self:flex-start;background:rgba(255,255,255,.75);border-radius:999px;padding:7px 12px;font-size:13.5px;color:#3a4246;white-space:nowrap}
.chip::before{content:"";display:inline-block;width:8px;height:8px;border-radius:50%;background:#b3babd;margin-right:6px;vertical-align:1px}
.chip.verde::before{background:#2fbf71}.chip.naranja::before{background:#ef9b3b}
.foto{position:relative;margin:26px -6px 8px}.foto img{display:block;width:100%;position:relative;z-index:1}
.foto::after{content:"";position:absolute;left:6%;right:6%;bottom:-6px;height:22px;border-radius:50%;background:radial-gradient(rgba(0,0,0,.3),transparent 70%)}
.reporte{text-align:center;color:#8a9296;font-size:13.5px;margin-bottom:18px}
.acciones{display:grid;grid-template-columns:repeat(4,1fr);text-align:center}
.acciones button,.acciones a{all:unset;cursor:pointer;display:grid;justify-items:center;gap:6px;font-size:13px;color:#4a5256}
.acciones svg{width:30px;height:30px;fill:none;stroke:currentColor;stroke-width:1.6;stroke-linecap:round;stroke-linejoin:round;color:#1d2124}
.acciones .si,.acciones .si svg{color:#ef6b3b}
.datos{display:grid;grid-template-columns:repeat(3,1fr);gap:8px;text-align:center}
.datos small{display:block;color:#8a9296;font-size:12px}.datos b{font-size:17px;font-weight:600}.datos .no b{color:#b3babd;font-weight:500;font-size:15px}
#mapa{height:300px;border-radius:14px;margin:-4px -4px 10px;z-index:0;background:#eef1f0}
.carro{width:26px;height:26px;border-radius:50%;background:#1d2124;border:3px solid #fff;box-shadow:0 0 0 7px rgba(29,33,36,.18),0 2px 8px rgba(0,0,0,.4)}
.oscuro{filter:invert(1) hue-rotate(200deg) brightness(.9) contrast(.9) saturate(.6)}
.estilos,.dias{display:flex;gap:6px;flex-wrap:wrap;align-items:center;margin:0 0 12px}
.estilos button,.dias button,.fecha{all:unset;cursor:pointer;position:relative;padding:6px 14px;border-radius:999px;font-size:13.5px;background:#eef1f0;color:#4a5256}
.estilos button.si,.dias button.si{background:#1d2124;color:#fff}
.fecha input{position:absolute;inset:0;opacity:0;cursor:pointer;padding:0}
.fila{display:flex;justify-content:space-between;align-items:baseline;gap:8px;margin-bottom:8px}.fila h2{font-size:16px;margin:0}.fila span{color:#8a9296;font-size:13px;text-align:right}
#viajes{display:grid}
.viaje{all:unset;cursor:pointer;display:flex;justify-content:space-between;gap:8px;padding:10px 6px;border-top:1px solid #edf0ef;font-size:14.5px;border-radius:10px}
.viaje span{color:#8a9296;font-size:13px}.viaje.si{background:#eef1f0}
.leyenda{display:flex;gap:4px;align-items:center;flex-wrap:wrap;color:#8a9296;font-size:11.5px;margin-top:8px}
.leyenda i{width:14px;height:4px;border-radius:2px;background:var(--c);margin-left:6px}
.leaflet-control-attribution{font-size:10px}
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
header('Referrer-Policy: strict-origin-when-cross-origin');   // OpenStreetMap exige saber de qué sitio se piden los mapas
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
    foreach ($r as $f) { $la = grados(num($f['dbLat'] ?? null) ?? 0, 90); $lo = grados(num($f['dbLon'] ?? null) ?? 0, 180); if ($la || $lo) $l[] = [$la, $lo, (int)(num($f['nTime'] ?? null) ?? 0), (int)round(num($f['nSpeed'] ?? null) ?? 0), voltaje($f['strOther'] ?? '')]; }
    usort($l, fn($a, $b) => $a[2] <=> $b[2]);
    return $l;
}
function viajes(array $l): array {
    $vs = []; $cur = null; $quieto = 0;
    foreach ($l as $i => $q) {
        $anda = $q[3] > 3;
        if ($cur !== null && ($q[2] - $l[$i - 1][2] > 300 || (!$anda && $q[2] - $quieto > 300))) { if ($cur['fin'] > $cur['ini']) $vs[] = $cur; $cur = null; }
        if ($anda) $quieto = $q[2];
        if ($cur === null) { if (!$anda) continue; $cur = ['ini' => $q[2], 'fin' => $q[2], 'km' => 0.0, 'vmax' => 0, 'desde' => $i, 'hasta' => $i]; $quieto = $q[2]; }
        if ($i > $cur['desde']) { $d = metros($l[$i - 1], $q); if ($d < 5000) $cur['km'] += $d / 1000; }
        if ($anda) { $cur['fin'] = $q[2]; $cur['hasta'] = $i; }
        $cur['vmax'] = max($cur['vmax'], $q[3]);
    }
    if ($cur !== null && $cur['fin'] > $cur['ini']) $vs[] = $cur;
    return array_map(fn($v) => ['ini' => $v['ini'], 'fin' => $v['fin'], 'km' => round($v['km'], 1), 'vmax' => $v['vmax'], 'desde' => $v['desde'], 'hasta' => $v['hasta']], $vs);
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
if ($a === 'pos' || $a === 'dia') {   // los datos (JSON) para el mapa
    header('Content-Type: application/json; charset=utf-8');
    if ($a === 'pos' || empty($_SESSION['equipo'])) {
        $p = ultima();
        if (!$p) { echo json_encode(['error' => 'El rastreador no respondió. Intenta otra vez en un momento.']); exit; }
        $_SESSION['equipo'] = $p['equipo'];
        if ($a === 'pos') { unset($p['equipo']); echo json_encode($p); exit; }
    }
    // un día (por defecto hoy): los puntos con su velocidad, los km, los viajes y la velocidad máxima
    $d = preg_match('/^\d{4}-\d{2}-\d{2}$/', (string)($_GET['d'] ?? '')) ? strtotime($_GET['d']) : strtotime('today');
    $l = recorrido($_SESSION['equipo'], $d, min(time(), $d + 86399));
    $vs = viajes($l); $andando = array_sum(array_map(fn($v) => $v['fin'] - $v['ini'], $vs));
    echo json_encode(['puntos' => array_map(fn($x) => [round($x[0], 6), round($x[1], 6), $x[2], $x[3]], $l), 'km' => round(km($l), 1), 'viajes' => $vs,
        'vmax' => $l ? max(array_column($l, 3)) : 0, 'andando' => $andando]);
    exit;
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
<div class="app">
  <div class="top"><h1>Mi Ora</h1><a href="?a=salir">Salir</a></div>
  <div class="lugar"><i id="letra">P</i><span id="estado">Buscando el carro…</span></div>
  <div class="cifras">
    <div class="cifra"><b id="vVolt">—</b><small>V<em>batería 12 V</em></small><div class="barra"><i id="bVolt"></i></div></div>
    <div class="cifra"><b id="vVel">—</b><small>km/h</small><div class="barra"><i id="bVel"></i></div></div>
    <span id="chip" class="chip">…</span>
  </div>
  <div class="foto"><img src="ora5.png" alt="Mi Ora 5"></div>
  <div class="reporte">Último reporte: <span id="vRep">—</span></div>

  <div class="card acciones">
    <button id="act"><svg viewBox="0 0 24 24"><path d="M4 12a8 8 0 0 1 14-5.3M20 12a8 8 0 0 1-14 5.3M18 3v4h-4M6 21v-4h4"/></svg>Actualizar</button>
    <button id="ubic" class="si"><svg viewBox="0 0 24 24"><path d="M12 21s-7-6.2-7-11a7 7 0 0 1 14 0c0 4.8-7 11-7 11z"/><circle cx="12" cy="10" r="2.5"/></svg>Ubicación</button>
    <a id="gmaps" target="_blank" rel="noopener"><svg viewBox="0 0 24 24"><path d="M3 6l6-2 6 2 6-2v14l-6 2-6-2-6 2z M9 4v14 M15 6v14"/></svg>Google Maps</a>
    <button id="sat"><svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3c3 3.5 3 14.5 0 18M12 3c-3 3.5-3 14.5 0 18"/></svg>Satélite</button>
  </div>

  <div class="card datos">
    <div><small id="dDia">Hoy</small><b id="dKm">—</b></div>
    <div><small>Máxima</small><b id="dMax">—</b></div>
    <div class="no" title="La batería del carro llega cuando la app del celular la mande"><small>Batería del carro</small><b>— %</b></div>
  </div>

  <div class="card">
    <div id="mapa"></div>
    <div class="estilos" role="group" aria-label="Apariencia del mapa">
      <button data-e="claro">Claro</button><button data-e="oscuro">Oscuro</button><button data-e="satelite">Satélite</button><button data-e="calles">Calles</button>
    </div>
    <div class="fila"><h2>Recorridos</h2><span id="resumen">Cargando…</span></div>
    <div class="dias"><button data-d="0" class="si">Hoy</button><button data-d="1">Ayer</button><label class="fecha">Otro día<input type="date" id="fecha"></label></div>
    <div id="viajes"></div>
    <div class="leyenda">velocidad <i style="--c:#2fbf71"></i>&lt;20 <i style="--c:#4fa8e0"></i>&lt;50 <i style="--c:#ef9b3b"></i>&lt;80 <i style="--c:#e5483f"></i>80+ km/h</div>
  </div>
</div>
<script>
const $ = id => document.getElementById(id);
const m = L.map('mapa', { zoomControl: false }).setView([4.6, -74.1], 12);
// apariencias del mapa: todas sin clave (OpenStreetMap y Esri)
const ESTILOS = {
  claro: () => L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '© OpenStreetMap' }),
  oscuro: () => L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, className: 'oscuro', attribution: '© OpenStreetMap' }),
  satelite: () => L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}', { maxZoom: 19, maxNativeZoom: 17, attribution: '© Esri' }),
  calles: () => L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/{z}/{y}/{x}', { maxZoom: 19, maxNativeZoom: 17, attribution: '© Esri' }),
};
let capa = null, actual = 'claro', antes = 'claro';
function estilo(e) {
  if (!ESTILOS[e]) e = 'claro';
  if (e !== 'satelite') antes = e;
  actual = e; if (capa) capa.remove(); capa = ESTILOS[e]().addTo(m);
  document.querySelectorAll('.estilos button').forEach(b => b.classList.toggle('si', b.dataset.e === e));
  $('sat').classList.toggle('si', e === 'satelite');
  localStorage.setItem('estilo', e);
}
document.querySelectorAll('.estilos button').forEach(b => b.onclick = () => estilo(b.dataset.e));
$('sat').onclick = () => estilo(actual === 'satelite' ? antes : 'satelite');
estilo(localStorage.getItem('estilo'));

let pin = null, ruta = L.layerGroup().addTo(m), puntos = [], centrado = false;
const hora = t => new Date(t * 1000).toLocaleTimeString('es-CO', { hour: 'numeric', minute: '2-digit' });
const hace = t => { const s = Math.max(0, Date.now() / 1000 - t); return s < 90 ? 'ahora' : s < 3600 ? 'hace ' + Math.round(s / 60) + ' min' : s < 86400 ? 'hace ' + Math.round(s / 3600) + ' h' : 'hace ' + Math.round(s / 86400) + ' días'; };
const dur = s => s < 3600 ? Math.round(s / 60) + ' min' : Math.floor(s / 3600) + ' h ' + String(Math.round(s % 3600 / 60)).padStart(2, '0');
const coma = x => String(x).replace('.', ',');
const color = v => v < 20 ? '#2fbf71' : v < 50 ? '#4fa8e0' : v < 80 ? '#ef9b3b' : '#e5483f';
const barra = (id, p, c) => { $(id).style.width = Math.max(0, Math.min(100, p)) + '%'; $(id).style.background = c; };
async function pedir(q) { const r = await fetch('?a=' + q, { cache: 'no-store' }); if (!r.ok) throw new Error('red'); return r.json(); }

async function cargarPos() {
  try {
    const r = await pedir('pos');
    if (r.error) { $('estado').textContent = r.error; return; }
    const ll = [r.la, r.lo];
    if (!pin) pin = L.marker(ll, { icon: L.divIcon({ className: '', html: '<div class="carro"></div>', iconSize: [26, 26] }), zIndexOffset: 1000 }).addTo(m); else pin.setLatLng(ll);
    const anda = r.vel > 3;
    $('letra').textContent = anda ? 'D' : 'P';
    $('estado').textContent = anda ? 'En movimiento' : 'Parqueado' + (r.desde ? ' desde las ' + hora(r.desde) : '');
    $('chip').textContent = anda ? 'Andando' : r.prendido ? 'Encendido' : r.prendido === false ? 'Apagado' : 'Sin dato';
    $('chip').className = 'chip ' + (anda || r.prendido ? 'verde' : r.prendido === false ? 'naranja' : '');
    $('vVel').textContent = r.vel; barra('bVel', r.vel / 1.2, color(r.vel));
    $('vVolt').textContent = r.volt ? coma(r.volt.toFixed(1)) : '—';
    if (r.volt) barra('bVolt', (r.volt - 11.5) / 3 * 100, r.volt < 12.2 ? '#e5483f' : r.volt < 12.5 ? '#ef9b3b' : '#2fbf71');   // 11,5 V vacía … 14,5 V cargando
    $('vRep').textContent = hace(r.t) + ' · ' + hora(r.t);
    $('gmaps').href = 'https://www.google.com/maps/search/?api=1&query=' + r.la + ',' + r.lo;
    if (!centrado) { m.setView(ll, 16); centrado = true; }
  } catch (e) { $('estado').textContent = 'Sin conexión. Recarga la página.'; }
}

// la ruta del día, cada tramo con el color de su velocidad
function pintar(desde, hasta, encuadrar) {
  ruta.clearLayers();
  for (let i = Math.max(1, desde); i <= hasta && i < puntos.length; i++) {
    const a = puntos[i - 1], b = puntos[i];
    if (b[2] - a[2] > 300) continue;   // el rastreador estuvo callado: no se une
    L.polyline([[a[0], a[1]], [b[0], b[1]]], { color: color(b[3]), weight: 5, opacity: .9 }).addTo(ruta);
  }
  const sel = puntos.slice(Math.max(0, desde), hasta + 1).map(p => [p[0], p[1]]);
  if (encuadrar && sel.length > 1) m.fitBounds(L.latLngBounds(sel), { padding: [30, 30] });
}
async function cargarDia(d, nombre) {
  $('resumen').textContent = 'Cargando…'; $('viajes').innerHTML = ''; ruta.clearLayers();
  $('dDia').textContent = nombre; $('dKm').textContent = '—'; $('dMax').textContent = '—';
  try {
    const r = await pedir('dia' + (d ? '&d=' + d : ''));
    if (r.error) { $('resumen').textContent = r.error; return; }
    puntos = r.puntos || [];
    if (puntos.length < 2) { $('resumen').textContent = 'Ese día no se movió.'; $('dKm').textContent = '0 km'; return; }
    $('dKm').textContent = coma(r.km) + ' km'; $('dMax').textContent = r.vmax + ' km/h';
    $('resumen').textContent = r.viajes.length + (r.viajes.length === 1 ? ' viaje' : ' viajes') + ' · andando ' + dur(r.andando);
    r.viajes.forEach(v => {
      const b = document.createElement('button'); b.className = 'viaje';
      b.innerHTML = '<b></b><span></span>';
      b.querySelector('b').textContent = hora(v.ini) + ' – ' + hora(v.fin);
      b.querySelector('span').textContent = coma(v.km) + ' km · ' + dur(v.fin - v.ini) + ' · máx ' + v.vmax;
      b.onclick = () => { document.querySelectorAll('.viaje').forEach(x => x.classList.toggle('si', x === b)); pintar(v.desde, v.hasta, true); };
      $('viajes').appendChild(b);
    });
    pintar(0, puntos.length - 1, true);
  } catch (e) { $('resumen').textContent = 'No pude traer el recorrido.'; }
}
const iso = dt => dt.toLocaleDateString('en-CA');   // AAAA-MM-DD en la hora de aquí
document.querySelectorAll('.dias button').forEach(b => b.onclick = () => {
  document.querySelectorAll('.dias button').forEach(x => x.classList.toggle('si', x === b)); $('fecha').value = '';
  const dt = new Date(); dt.setDate(dt.getDate() - +b.dataset.d); cargarDia(b.dataset.d === '0' ? '' : iso(dt), b.textContent);
});
$('fecha').max = iso(new Date());
$('fecha').onchange = e => { if (!e.target.value) return; document.querySelectorAll('.dias button').forEach(x => x.classList.remove('si')); cargarDia(e.target.value, e.target.value.slice(5).split('-').reverse().join('/')); };
$('act').onclick = () => { centrado = false; cargarPos(); };
$('ubic').onclick = () => { if (pin) m.setView(pin.getLatLng(), 17); $('mapa').scrollIntoView({ behavior: 'smooth', block: 'center' }); };
cargarPos().then(() => cargarDia('', 'Hoy'));
setInterval(() => { if (!document.hidden) cargarPos(); }, 60000);
</script>
H;
}
function pagina(string $titulo, string $cuerpo): void {
    header("Content-Security-Policy: default-src 'self'; script-src 'self' 'unsafe-inline' https://unpkg.com; style-src 'self' 'unsafe-inline' https://unpkg.com; img-src 'self' data: https://tile.openstreetmap.org https://server.arcgisonline.com; connect-src 'self'; form-action 'self'; frame-ancestors 'none'");
    echo '<!DOCTYPE html><html lang="es"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="robots" content="noindex,nofollow">'
        . '<title>' . e($titulo) . '</title><link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css" integrity="sha256-p4NxAoJBhIIN+hmNHrzRCf9tD/miZyoHS5obTRR9BMY=" crossorigin="">'
        . '<script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js" integrity="sha256-20nQCchB9co0qIjJZRGuk2/Z9VM+kNiyxNV1lvTlZBo=" crossorigin=""></script><style>' . ESTILO . '</style></head><body>' . $cuerpo . '</body></html>';
}
