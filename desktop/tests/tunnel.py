#!/usr/bin/env python3
"""The service and a core on Linux with a real tunnel. Needs root, /dev/net/tun and a way to the internet.

    tunnel.py FOLDER PROFILES CORE

FOLDER has waevue-service, the cores, geoip.dat and geosite.dat. PROFILES is the JSON that
android/backend/cmd/tunneltest prints with -json; its two servers must be reachable from here. CORE is
xray or mihomo.
"""
import json, os, signal, socket, struct, subprocess, sys, time

folder, profiles, core = sys.argv[1], json.load(open(sys.argv[2])), sys.argv[3]
PROGRAM = {'xray': 'waevue-engine', 'mihomo': 'waevue-mihomo'}[core]
SOCKET = '/var/run/waevue/service.sock'
RESOLV = '/etc/resolv.conf'
failed = 0


def check(name, good, detail=''):
    global failed
    failed += not good
    print(('ok    ' if good else 'FAIL  ') + name, '' if good else detail, flush=True)


def call(cmd, **fields):
    with socket.socket(socket.AF_UNIX) as s:
        s.settimeout(60)
        s.connect(SOCKET)
        body = json.dumps(dict(cmd=cmd, **fields)).encode()
        s.sendall(struct.pack('<I', len(body)) + body)
        size, answer = struct.unpack('<I', s.recv(4, socket.MSG_WAITALL))[0], b''
        while len(answer) < size:
            answer += s.recv(65536)
        return json.loads(answer)


def as_user(uid, cmd):
    """The answer that another user of this computer gets."""
    read, write = os.pipe()
    if os.fork() == 0:
        try:
            os.setgid(uid)
            os.setuid(uid)
            os.write(write, json.dumps(call(cmd)).encode())
        finally:
            os._exit(0)
    os.close(write)
    os.wait()
    with os.fdopen(read) as f:
        return json.loads(f.read() or 'null')


def run(command):
    return subprocess.run(command, shell=True, capture_output=True, text=True).stdout.strip()


def site(url='https://example.com', limit=8):
    return run(f'curl -s -m {limit} -o /dev/null -w "%{{http_code}}" {url}')


def six(url='https://[2606:4700:4700::1111]/', limit=8):
    """The answer over IPv6 and how long it took."""
    code, seconds = run(f'curl -6 -g -s -m {limit} -o /dev/null -w "%{{http_code}} %{{time_total}}" "{url}"').split()
    return code, float(seconds)


def interface():
    return os.path.exists('/sys/class/net/waevue0')


def until(condition, limit=10):
    end = time.time() + limit
    while time.time() < end:
        if condition():
            return True
        time.sleep(0.1)
    return False


def start():
    service = subprocess.Popen([os.path.join(folder, 'waevue-service'), 'run'])
    until(lambda: os.path.exists(SOCKET))
    time.sleep(0.2)
    return service


def tunnel(profile, routes=None, apps=(), **more):
    return dict(more, core=core, server=dict(name='Test', code='DE'), profile=profile, routes=routes or {'mask': 1},
                dns=['1.1.1.1', '1.0.0.1'], ads=True, strict=True, mtu=1400, apps=list(apps))


def rule(app, route='', down=0, up=0):
    return dict(app=app, route=route, down=down, up=up)


def apps():
    return {app['id']: app for app in call('apps')['Ok']}


def opened():
    """A connection of this program, kept open."""
    s = socket.create_connection(('1.1.1.1', 80), 8)
    # The core reaches the server only when there is something to send.
    s.sendall(b'GET / HTTP/1.1\r\n')
    # Half a request: a core may wait a moment for the rest of it, to see the name of the site.
    time.sleep(2)
    s.settimeout(3)
    return s


def sent(route):
    """Whether something has gone there: the totals are those of the last full second."""
    return until(lambda: call('traffic', after=0)['Ok']['total'][route * 2] > 0, 3)


def ended(s):
    try:
        return s.recv(1) == b''
    except TimeoutError:
        return False
    except OSError:
        return True


CURL = os.path.realpath('/usr/bin/curl')
PYTHON = os.path.realpath(sys.executable)


before, routes = open(RESOLV).read(), run('ip route')
service = start()
status = call('status')['Ok']
check('off at first', status['phase'] == 'off' and not interface(), status)
chain = {'chain': True, 'outbounds': [p['outbounds'][0] for p in profiles]}
check('profiles are checked', call('check', core=core, profiles=[profiles[0], chain, {'outbounds': []}, {}]) == {'Ok': [True, True, False, False]})
check('a ping without a tunnel', call('probe', core=core, profile=profiles[0], direct=False).get('Ok', -1) > 0)
# As on the phones, Xray does not ping private addresses, and the servers of this test have such.
direct = call('probe', core=core, profile=profiles[0], direct=True).get('Ok')
check('a ping of the server itself', direct == -1 if core == 'xray' else direct > 0, direct)
found = [call('inspect', core=core, profile=p)['Ok'] for p in profiles]
check('servers are inspected', all(f['ms'] > 0 and f['ip'] for f in found) and [f['ipv6'] for f in found] == [True, False], found)
check('a ping through two servers', call('probe', core=core, profile=chain, direct=False).get('Ok', -1) > 0)
check('rules', call('rules', rules=['a.org', '10.0.0.0/8', '?', 'geosite:nope']) == {'Ok': [1, 2, 0, -1]})
check('categories', '\nsite\tgoogle\t' in call('geo')['Ok'])
check('no programs without a tunnel', 'Err' in call('apps') and 'Err' in call('traffic', after=0))
check('system accounts are refused', 'Err' in (as_user(33, 'status') or {'Err': 1}))
check('people are not', as_user(1500, 'status')['Ok']['phase'] == 'off')

broken = tunnel(profiles[0], {'mask': 1, 'block': {'domains': ['geosite:nope']}})
answer = call('connect', **broken)
check('a missing list is named', 'geosite:nope' in answer.get('Err', ''), answer)
check('a failure leaves nothing', not interface() and open(RESOLV).read() == before)

answer = call('connect', **tunnel(profiles[0]))
check('connects', answer == {'Ok': None}, answer)
status = call('status')['Ok']
check('on', status['phase'] == 'on' and status['server']['name'] == 'Test' and status['core'] == core, status)
check('DNS is replaced', '1.1.1.1' in open(RESOLV).read())
check('sites open', site() == '200')
check('also over IPv6', six()[0] == '301', call('logs', after=0))
check('traffic is counted', call('status')['Ok']['down'] > 0)
info = call('info')['Ok']
check('the exit is known', info['ms'] > 0 and info['ip'] and info['other'] == '', info)
found = call('inspect', core=core, profile=profiles[1])['Ok']
check('another server is inspected past the tunnel', found['ms'] > 0 and found['ip'], found)
check('Russian sites are blocked', site('https://ya.ru', 4) == '000')
check('advertising is blocked', site('https://doubleclick.net', 4) == '000')
check('no second tunnel', 'Err' in call('connect', **tunnel(profiles[0])))
other = as_user(1500, 'status')['Ok']
check('another user sees no server', other['foreign'] and other['server'] is None, other)
check('and cannot disconnect', 'Err' in as_user(1500, 'disconnect') and call('status')['Ok']['phase'] == 'on')

until(lambda: call('traffic', after=0)['Ok']['seq'] > 2)
traffic = call('traffic', after=0)['Ok']
total = traffic['total']
check('seconds are kept', len(traffic['samples']) == traffic['seq'] > 2 and sum(s[0] for s in traffic['samples']) == total[0], traffic)
check('proxied and blocked are apart', total[0] > 0 and total[2] == 0 and total[6] >= 2, total)
known = apps()
check('programs are known', CURL in known and known[CURL]['down'] > 1000 and known[CURL]['blocked'] >= 2, known)
conns = call('connections', app=CURL)['Ok']
check('with their connections', any(c['host'] == 'example.com' and c['route'] == 0 and c['ended'] and c['down'] > 1000 for c in conns)
      and any(c['host'] == 'ya.ru' and c['route'] == 2 for c in conns), conns)

idle = opened()
mine = call('connections', app=PYTHON)['Ok']
check('an open connection is shown', len(mine) == 1 and not mine[0]['ended'] and mine[0]['address'] == '1.1.1.1:80', mine)
call('close', app=PYTHON, connection=mine[0]['id'])
check('and closed', ended(idle) and apps()[PYTHON]['open'] == 0)

SIZE = 1_500_000
load = f'curl -s -m 30 -o /dev/null -w "%{{http_code}} %{{time_total}} %{{size_download}}" https://speed.cloudflare.com/__down?bytes={SIZE}'
fast = run(load).split()
call('app_rules', rules=[rule(CURL, down=300_000)])
slow = run(load).split()
check('a program can be slowed down', fast[2] == slow[2] == str(SIZE) and 4 < float(slow[1]) < 8 and float(fast[1]) < 4, (fast, slow))
call('app_rules', rules=[rule(CURL, 'block')])
check('or blocked', site(limit=4) == '000')
idle = opened()
call('app_rules', rules=[])
check('and set free', site() == '200')
check('others are left alone', not ended(idle))

idle = opened()
answer = call('switch', server=dict(name='Second', code='FR'), profile=profiles[1])
check('switches', answer == {'Ok': None} and call('status')['Ok']['server']['name'] == 'Second', answer)
check('old connections are closed', ended(idle))
check('sites open again', site() == '200')
answer = call('switch', server=dict(name='Both', code='FR'), profile=chain)
check('goes through two servers', answer == {'Ok': None} and site() == '200' and call('info')['Ok']['ms'] > 0, answer)
pings = [call(cmd, core=core, profile=p, **more)['Ok'] for p in (profiles[0], chain) for cmd, more in (('probe', dict(direct=False)), ('inspect', {}))]
check('measuring leaves the chain alone', site() == '200' and call('info')['Ok']['ms'] > 0, pings)
dead = json.loads(json.dumps(profiles[1]))
dead['outbounds'][0]['settings']['vnext'][0]['port'] = 9
call('switch', server=dict(name='Dead', code='FR'), profile=dead)
check('a dead server lets nothing past', site(limit=4) == '000' and interface())
call('app_rules', rules=[rule(CURL, 'direct')])
direct = run('curl -s -m 8 -o /dev/null -w "%{http_code}" https://1.1.1.1/')
check('but a program that goes directly', direct in ('200', '301') and sent(1), direct)
check('its names are still asked for in the tunnel', site(limit=4) == '000')
call('switch', server=dict(name='Test', code='DE'), profile=profiles[0])

run(f'pkill -KILL {PROGRAM}')
check('a killed core comes back', until(lambda: call('status')['Ok']['phase'] == 'on' and interface()) and site() == '200')
check('with the rules of the programs', sent(1))

# The computer may have no network when a core is to start again, as after sleep.
way = run('ip route show default table main')
card = way.split(' dev ')[1].split()[0]
run(f'ip link set {card} down; pkill -KILL {PROGRAM}')
time.sleep(4)
run(f'ip link set {card} up; ip route add {way}')
check('comes back once there is a network', until(lambda: call('status')['Ok']['phase'] == 'on' and site(limit=4) == '200', 40), call('status'))

# A core that stands still for a while sees the same as one whose computer sleeps.
call('app_rules', rules=[])
call('switch', server=dict(name='Test', code='DE'), profile=profiles[0])
run(f'pkill -STOP {PROGRAM}')
time.sleep(13)
run(f'pkill -CONT {PROGRAM}')
check('wakes up', until(lambda: 'соединение восстановлено' in json.dumps(call('logs', after=0), ensure_ascii=False), 12) and site() == '200', call('logs', after=0))

# Another network: the address is gone for a while and comes back.
run(f'ip link set {card} down')
time.sleep(5)
run(f'ip link set {card} up; ip route add {way}')
check('lives on in another network', until(lambda: site(limit=4) == '200', 30) and call('status')['Ok']['phase'] == 'on', call('logs', after=0))

service.kill()
service.wait()
check('the core does not outlive the service', until(lambda: not run(f'pgrep {PROGRAM}')) and not interface())
service = start()
check('DNS is restored after a crash', open(RESOLV).read() == before, open(RESOLV).read())

call('connect', **tunnel(chain, {'mask': 4}, [rule(PYTHON, 'block')]))
check('Russian sites go directly', site('https://ya.ru') not in ('000', ''))
check('others through two servers', site() == '200')
check('rules of programs hold from the start', ended(opened()))
check('disconnects', call('disconnect') == {'Ok': None} and call('status')['Ok']['phase'] == 'off')
check('everything is as before', open(RESOLV).read() == before and run('ip route') == routes and not interface())
call('connect', **tunnel(profiles[0], auto_ipv6=True))
check('IPv6 comes by itself', until(lambda: call('info')['Ok']['ipv6']) and six()[0] == '301', call('logs', after=0))
check('also for names', six('https://one.one.one.one/')[0] == '200', six('https://one.one.one.one/'))
call('switch', server=dict(name='Second', code='FR'), profile=profiles[1])
time.sleep(2)
code, seconds = six()
check('a server without IPv6 does not make programs wait', code == '000' and seconds < 2 and site() == '200', (code, seconds))
call('switch', server=dict(name='Test', code='DE'), profile=profiles[0])
check('and the next one has it again', until(lambda: six(limit=3)[0] == '301'))
call('disconnect')
call('connect', **tunnel(profiles[0], {'mask': 1, 'ipv6': False}))
check('IPv6 can be turned off', six()[0] == '000' and site() == '200')
call('disconnect')
run('ip tuntap add other0 mode tun && ip addr add 10.9.0.1/24 dev other0 && ip link set other0 up && ip route add 1.1.1.1 dev other0')
call('connect', **tunnel(profiles[0]))
info = call('info')['Ok']
check('another VPN is noticed', info['other'] == 'other0', info)
run('ip link del other0')
service.send_signal(signal.SIGTERM)
check('stops cleanly', service.wait(20) == 0 and open(RESOLV).read() == before and not interface() and site() == '200')
print('failed:', failed)
sys.exit(failed > 0)
