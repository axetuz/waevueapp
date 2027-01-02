#!/usr/bin/env python3
"""The service and both cores on macOS with a real tunnel. It changes the network of this computer for a
moment, so it is meant for a machine of GitHub Actions. tunnel.py checks more, on Linux.

    sudo python3 tunnel_macos.py FOLDER

FOLDER has waevue-service, waevue-engine, waevue-mihomo, geoip.dat, geosite.dat and tunneltest
(android/backend/cmd/tunneltest).
"""
import json, os, shutil, signal, socket, struct, subprocess, sys, time

SOCKET = '/var/run/waevue/service.sock'
# The service trusts only a folder of root.
HOME = '/opt/waevue'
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


def run(command):
    return subprocess.run(command, shell=True, capture_output=True, text=True).stdout.strip()


def site(url):
    for _ in range(3):
        code = run(f'curl -s -m 8 -o /dev/null -w "%{{http_code}}" {url}')
        if code != '000':
            break
    return code


def six(url, more='-6 -g'):
    """The answer and the address that it came from."""
    return run(f'curl {more} -s -m 8 -o /dev/null -w "%{{http_code}} %{{remote_ip}}" "{url}"').split()


def until(condition, limit):
    end = time.time() + limit
    while time.time() < end:
        if condition():
            return True
        time.sleep(0.5)
    return False


def dns():
    services = run('networksetup -listallnetworkservices').split('\n')[1:]
    return {name: run(f'networksetup -getdnsservers "{name}"') for name in services if not name.startswith('*')}


def routes():
    return [line.split()[:2] for line in run('netstat -rn -f inet').split('\n') if 'utun' in line]


folder = os.path.abspath(sys.argv[1])
os.makedirs(HOME, exist_ok=True)
for name in ['waevue-service', 'waevue-engine', 'waevue-mihomo', 'geoip.dat', 'geosite.dat', 'tunneltest']:
    shutil.copyfile(f'{folder}/{name}', f'{HOME}/{name}')
    os.chmod(f'{HOME}/{name}', 0o755)
card = run("route -n get default | awk '/interface:/ {print $2}'")
# Two lines for each: (1) Ethernet / (Hardware Port: Ethernet, Device: en0)
order = run('networksetup -listnetworkserviceorder').split('\n')
network = next(name.split(') ', 1)[1] for name, port in zip(order, order[1:]) if port.endswith(f'Device: {card})'))
# The servers are on this computer as well: what they open must not come back into the tunnel.
servers = subprocess.Popen([f'{HOME}/tunneltest', '-json', '-listen', '0.0.0.0', '-interface', card,
                            '-host', run(f'ipconfig getifaddr {card}')], stdout=subprocess.PIPE, text=True)
profile = json.loads(next(line for line in servers.stdout if line.startswith('[{')))[0]
before = dns(), routes()
service = subprocess.Popen([f'{HOME}/waevue-service', 'run'])
for _ in range(100):
    if os.path.exists(SOCKET):
        break
    time.sleep(0.1)
time.sleep(0.3)

for core, program in [('xray', 'waevue-engine'), ('mihomo', 'waevue-mihomo')]:
    print('---', core)
    answer = call('connect', core=core, server=dict(name='Test', code='DE'), profile=profile, routes={'mask': 1},
                  dns=['1.1.1.1', '1.0.0.1'], ads=True, strict=True, mtu=1400, apps=[], auto_ipv6=True)
    check('connects', answer == {'Ok': None}, answer)
    check('DNS is replaced', all(servers.split() == ['1.1.1.1', '1.0.0.1'] for servers in dns().values()), dns())
    check('sites open', site('https://example.com') == '200', call('logs', after=0))
    check('advertising is blocked', site('https://doubleclick.net') == '000')
    check('traffic is counted', call('status')['Ok']['down'] > 1000, call('status'))
    info = call('info')['Ok']
    check('the exit is known', info['ms'] > 0 and info['other'] == '', info)
    found = call('inspect', core=core, profile=profile)['Ok']
    check('a server is inspected past the tunnel', found['ms'] > 0 and found['ip'] and found['ipv6'], found)
    check('IPv6 comes by itself', until(lambda: call('info')['Ok']['ipv6'], 10), call('logs', after=0))
    check('addresses of IPv6 open', six('https://[2606:4700:4700::1111]/')[0] == '301', call('logs', after=0))
    # The system asks for such addresses only when it believes that there is IPv6.
    check('names have them too', until(lambda: six('https://one.one.one.one/')[-1].startswith('2606:'), 10), run('scutil --nwi; scutil --dns | head -20'))
    # A core that stands still for a while sees the same as one whose computer sleeps.
    run(f'pkill -STOP {program}')
    time.sleep(13)
    run(f'pkill -CONT {program}')
    woken = until(lambda: 'соединение восстановлено' in json.dumps(call('logs', after=0), ensure_ascii=False), 12)
    check('wakes up', woken and site('https://example.com') == '200', call('logs', after=0))
    run(f'networksetup -setnetworkserviceenabled "{network}" off')
    time.sleep(5)
    run(f'networksetup -setnetworkserviceenabled "{network}" on')
    check('lives on after the network was gone', until(lambda: site('https://example.com') == '200', 40), call('logs', after=0))
    check('disconnects', call('disconnect') == {'Ok': None})
    check('everything is as before', (dns(), routes()) == before, (dns(), routes(), before))
    check('sites open without the tunnel', site('https://example.com') == '200')

service.send_signal(signal.SIGTERM)
check('stops cleanly', service.wait(20) == 0)
servers.send_signal(signal.SIGINT)
print('failed:', failed)
sys.exit(failed > 0)
