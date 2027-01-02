"""What macOS does with IPv6 in the tunnel, and with the tunnel after the network was gone."""
import json, os, socket, struct, subprocess, sys, time
SOCKET, HOME = '/var/run/waevue/service.sock', '/opt/waevue'
mode, core, kind = sys.argv[1:4]
start = time.time()
def say(*a): print(f'[{time.time() - start:6.1f}]', *a, flush=True)
def call(cmd, **fields):
    with socket.socket(socket.AF_UNIX) as s:
        s.settimeout(60); s.connect(SOCKET)
        body = json.dumps(dict(cmd=cmd, **fields)).encode()
        s.sendall(struct.pack('<I', len(body)) + body)
        size, answer = struct.unpack('<I', s.recv(4, socket.MSG_WAITALL))[0], b''
        while len(answer) < size: answer += s.recv(65536)
        return json.loads(answer)
def run(c, limit=25):
    try: return subprocess.run(c, shell=True, capture_output=True, text=True, timeout=limit).stdout.strip()
    except subprocess.TimeoutExpired: return 'TIMEOUT'
def curl(args): return run(f'curl -s -m 6 -o /dev/null -w "%{{http_code}} %{{remote_ip}} %{{errormsg}}" {args}')
card = run("route -n get default | awk '/interface:/ {print $2}'")
ip = run(f'ipconfig getifaddr {card}')
servers = subprocess.Popen([f'{HOME}/{kind}', '-json', '-listen', '0.0.0.0', '-interface', card, '-host', ip], stdout=subprocess.PIPE, text=True)
profile = json.loads(next(l for l in servers.stdout if l.startswith('[{')))[0]
service = subprocess.Popen([f'{HOME}/waevue-service', 'run'])
while not os.path.exists(SOCKET): time.sleep(0.1)
time.sleep(0.5)
say('inspect', call('inspect', core=core, profile=profile))
say('connect', call('connect', core=core, server=dict(name='T', code='DE'), profile=profile, routes={'mask': 1}, dns=['1.1.1.1', '1.0.0.1'], ads=False, strict=True, mtu=1400, apps=[]))
time.sleep(1.5)
def look(what):
    say('---', what)
    say('v4', curl('-4 https://example.com/'), '| ip', curl('-4 https://1.1.1.1/'))
def names(what):
    """Whether programs get and use addresses of IPv6."""
    say('---', what)
    print(run('scutil --nwi; scutil --dns | grep -m3 -i "flags\\|reach"'))
    say('literal', curl('-6 "https://[2606:4700:4700::1111]/"'), '| name -6', curl('-6 https://one.one.one.one/'), '| name any', curl('https://one.one.one.one/'), '| v4', curl('-4 https://example.com/'))
    say('nscurl literal', run('nscurl "https://[2606:4700:4700::1111]/" 2>&1 | head -c 200'), '| only v6 name', run('nscurl https://ipv6.icanhazip.com/ 2>&1 | head -c 200'))
    for family in ('AF_UNSPEC', 'AF_INET6'):
        for flags in (0, socket.AI_ADDRCONFIG):
            try: r = sorted({a[4][0] for a in socket.getaddrinfo('one.one.one.one', 443, getattr(socket, family), 0, 0, flags)})
            except OSError as e: r = e
            say('getaddrinfo', family, flags, r)
    s = socket.socket(socket.AF_INET6, socket.SOCK_DGRAM)
    try: s.connect(('2606:4700:4700::1111', 443)); say('source', s.getsockname())
    except OSError as e: say('source', e)
if mode == 'variants':
    tun = [l.split(':')[0] for l in run('ifconfig').split('\n') if l.startswith('utun')]
    tun = next(t for t in tun if '10.177.77.1' in run(f'ifconfig {t}'))
    time.sleep(1); names('announced')
    print(run(f'ifconfig {tun}; echo show State:/Network/Global/IPv4 | scutil; echo show State:/Network/Global/IPv6 | scutil; echo show State:/Network/Global/DNS | scutil; netstat -rn -f inet | grep "default\\|{tun}"; netstat -rn -f inet6 | grep "default\\|{tun}"'))
    chrome = '"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" --headless=new --no-sandbox --disable-gpu --timeout=8000 --user-data-dir=/tmp/chrome6 --dump-dom'
    say('chrome', run(f'{chrome} https://ipv6.icanhazip.com/ 2>/dev/null | head -c 300'), '| v4', run(f'{chrome} https://ipv4.icanhazip.com/ 2>/dev/null | head -c 300'))
    say('info', call('info'))
    service_id = next(n.split(') ', 1)[1] for n, p in zip(run('networksetup -listnetworkserviceorder').split('\n'), run('networksetup -listnetworkserviceorder').split('\n')[1:]) if p.endswith(f'Device: {card})'))
    run(f'networksetup -setnetworkserviceenabled "{service_id}" off'); time.sleep(3)
    print(run('scutil --nwi; netstat -rn -f inet | grep default'))
    run(f'networksetup -setnetworkserviceenabled "{service_id}" on')
    for wait in (2, 3, 5, 10): time.sleep(wait); look(f'on again, {wait} s'); say('v6', curl('-6 https://one.one.one.one/'), call('info'))
    print(run('scutil --nwi; netstat -rn -f inet | grep default'))
elif mode == 'wake':
    look('before')
    program = 'waevue-engine' if core == 'xray' else 'waevue-mihomo'
    say('stop'); run(f'pkill -STOP {program}'); time.sleep(13); run(f'pkill -CONT {program}'); say('go on')
    for wait in (1, 2, 3): time.sleep(wait); look(f'{wait} s later')
    say('down'); run(f'ifconfig {card} down'); run(f'ipconfig set {card} NONE'); time.sleep(8); say(run('netstat -rn -f inet | head -12'))
    run(f'ipconfig set {card} DHCP; ifconfig {card} up'); say('up')
    for wait in (2, 3, 5, 10, 15):
        time.sleep(wait); look(f'{wait} s later'); say('server here', run(f'ipconfig getifaddr {card}'), '| phase', call('status')['Ok']['phase'])
elif mode == 'six':
    tun = run("ifconfig -l").split()[-1]
    print(run("for i in $(ifconfig -l); do case $i in utun*) ifconfig $i;; esac; done"))
    print(run('netstat -rn -f inet6 | grep -v fe80 | head -30'))
    print(run('scutil --dns | head -40; scutil --nwi'))
    look('IPv6')
    say('literal', curl('-6 "https://[2606:4700:4700::1111]/"'))
    say('name -6', curl('-6 https://one.one.one.one/'))
    say('name any', curl('https://one.one.one.one/'))
    say('only v6 name', curl('https://ipv6.icanhazip.com/'))
    say('NSURLSession', run('nscurl https://ipv6.icanhazip.com/ 2>&1 | head -5'))
    say('dscacheutil', run('dscacheutil -q host -a name one.one.one.one'))
    for family in ('AF_UNSPEC', 'AF_INET6'):
        for flags in (0, socket.AI_ADDRCONFIG):
            try: r = sorted({a[4][0] for a in socket.getaddrinfo('one.one.one.one', 443, getattr(socket, family), 0, 0, flags)})
            except OSError as e: r = e
            say('getaddrinfo', family, flags, r)
    s = socket.socket(socket.AF_INET6, socket.SOCK_DGRAM)
    try: s.connect(('2606:4700:4700::1111', 443)); say('source', s.getsockname())
    except OSError as e: say('source', e)
else:
    look('before')
    print(run('netstat -rn -f inet | head -40'))
    if mode == 'flap':
        say('down'); run(f'ifconfig {card} down'); time.sleep(8); run(f'ifconfig {card} up'); say('up')
    else:
        say('sleep', run('pmset relative wake 40; pmset sleepnow'))
        time.sleep(5)
    for wait in (3, 7, 10, 20, 30):
        time.sleep(wait); look(f'{wait} s later'); say('server here', run(f'ipconfig getifaddr {card}'), '| info', call('info'))
    print(run('netstat -rn -f inet | head -40; pmset -g log | tail -15'))
logs = json.dumps(call('logs', after=0), ensure_ascii=False).replace('\\n', '\n').split('\n')
print('\n'.join(l[:260] for l in logs[-40:]))
say(call('disconnect'))
service.terminate(); service.wait(20); servers.terminate()
