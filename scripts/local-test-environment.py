# -*- coding: utf-8 -*-
"""Reproducible local preparation; credentials remain in memory or Windows DPAPI storage.
Use the bundled Python: configure, start, status, smoke, or fault DEVICE MODE.
This is readiness verification, not the formal 95-case campaign.
"""
import argparse, base64, concurrent.futures, contextlib, ctypes, datetime, hashlib, json, os, pathlib, shutil, signal, socket, subprocess, sys, threading, time, zipfile
import urllib.request, urllib.error
IS_WINDOWS = os.name == 'nt'
if IS_WINDOWS:
    import msvcrt, winreg

PROCESS_LOCK = threading.Lock()

ROOT=pathlib.Path(__file__).resolve().parents[1]
LOCAL=ROOT/'.local-test'; LOCAL.mkdir(exist_ok=True)
EVIDENCE=ROOT/'document/test-evidence'; EVIDENCE.mkdir(parents=True,exist_ok=True)
BASE='http://127.0.0.1:8080/api/v1'
FIXTURES=ROOT/'scripts/test-fixtures'

def load(path): return json.loads(path.read_text(encoding='utf-8'))
def save(path,data): path.write_text(json.dumps(data,ensure_ascii=False,indent=2),encoding='utf-8')
def stamp(): return datetime.datetime.now().astimezone().isoformat()

class Blob(ctypes.Structure): _fields_=[('size',ctypes.c_ulong),('data',ctypes.POINTER(ctypes.c_ubyte))]
def protect(raw, decrypt=False):
    buf=ctypes.create_string_buffer(raw); source=Blob(len(raw),ctypes.cast(buf,ctypes.POINTER(ctypes.c_ubyte))); dest=Blob()
    if decrypt: ok=ctypes.windll.crypt32.CryptUnprotectData(ctypes.byref(source),None,None,None,None,0,ctypes.byref(dest))
    else: ok=ctypes.windll.crypt32.CryptProtectData(ctypes.byref(source),'TIP local simulators',None,None,None,0,ctypes.byref(dest))
    if not ok: raise RuntimeError('Windows credential encryption failed')
    try: return ctypes.string_at(dest.data,dest.size)
    finally: ctypes.windll.kernel32.LocalFree(dest.data)
def secrets():
    if IS_WINDOWS:
        p=LOCAL/'device-credentials.dpapi'
        return json.loads(protect(base64.b64decode(p.read_bytes()),True)) if p.exists() else {}
    p=LOCAL/'device-credentials.json'
    return load(p) if p.exists() else {}
def store_secrets(values):
    if IS_WINDOWS:
        (LOCAL/'device-credentials.dpapi').write_bytes(base64.b64encode(protect(json.dumps(values).encode())))
        return
    p=LOCAL/'device-credentials.json'
    save(p,values)
    os.chmod(p,0o600)

def account(role='配置管理员'):
    environment=env()
    if environment.get('TIP_ADMIN_USERNAME') and environment.get('TIP_ADMIN_PASSWORD'):
        return environment['TIP_ADMIN_USERNAME'],environment['TIP_ADMIN_PASSWORD']
    rows=[[v.strip() for v in line.strip().strip('|').split('|')] for line in (ROOT/'user.md').read_text(encoding='utf-8-sig').splitlines() if line.strip().startswith('|')]
    row=next(row for row in rows[1:] if role in row[0]); return row[1],row[2]

def request(url,method='GET',data=None,token=None,timeout=75):
    headers={'Content-Type':'application/json'}
    if token: headers['Authorization']='Bearer '+token
    body=json.dumps(data,ensure_ascii=False).encode() if data is not None else None
    try:
        with urllib.request.urlopen(urllib.request.Request(url,body,headers,method=method),timeout=timeout) as res:
            return json.loads(res.read())
    except urllib.error.HTTPError as ex:
        try:
            error=json.loads(ex.read()); message=error.get('message',error.get('error','request failed'))
        except Exception: message='request failed'
        raise RuntimeError(f'HTTP {ex.code}: {message}') from None

class API:
    def __init__(self,role='配置管理员'):
        username,password=account(role)
        response=request(BASE+'/auth/login','POST',{'username':username,'password':password})
        self.token=response['data']['token']; self.role=response['data']['user']['role']
    def __call__(self,path,method='GET',data=None):
        result=request(BASE+path,method,data,self.token)
        if result.get('code') not in (0,200): raise RuntimeError(f"API {result.get('code')}: {result.get('message')}")
        return result.get('data')

def env():
    result=os.environ.copy()
    env_file=LOCAL/'.env'
    if env_file.exists():
        for raw_line in env_file.read_text(encoding='utf-8').splitlines():
            line=raw_line.strip()
            if not line or line.startswith('#') or '=' not in line: continue
            k,v=line.split('=',1); k=k.strip(); v=v.strip().strip('"').strip("'")
            if k and not result.get(k): result[k]=v
    if IS_WINDOWS:
        for name in ['DASHSCOPE_API_KEY','DASHSCOPE_BASE_URL','FALLBACK_MODEL_API_KEY','FALLBACK_MODEL_BASE_URL','FALLBACK_MODEL_NAME','PLANNING_ACTIVE_MODE','PLANNING_FALLBACK_ENABLED','MOONSHOT_API_KEY','MOONSHOT_MODEL','MOONSHOT_BASE_URL','PLANNING_MODEL_PROVIDER','DEVICE_CREDENTIAL_ENCRYPTION_KEY','DB_HOST','DB_PORT','DB_NAME','DB_USERNAME','DB_PASSWORD','REDIS_HOST','REDIS_PORT','REDIS_PASSWORD']:
            if result.get(name): continue
            for root,path in [(winreg.HKEY_CURRENT_USER,'Environment'),(winreg.HKEY_LOCAL_MACHINE,r'SYSTEM\CurrentControlSet\Control\Session Manager\Environment')]:
                try:
                    with winreg.OpenKey(root,path) as key: result[name]=str(winreg.QueryValueEx(key,name)[0])
                    break
                except OSError: pass
    return result

@contextlib.contextmanager
def startup_lock():
    lock_path=LOCAL/'startup.lock'
    fp=open(lock_path,'a+b')
    locked=False
    try:
        fp.seek(0)
        if lock_path.stat().st_size==0:
            fp.write(b'L'); fp.flush(); fp.seek(0)
        try:
            if IS_WINDOWS: msvcrt.locking(fp.fileno(),msvcrt.LK_NBLCK,1)
            else:
                import fcntl
                fcntl.flock(fp.fileno(),fcntl.LOCK_EX|fcntl.LOCK_NB)
            locked=True
        except OSError:
            raise RuntimeError('检测到另一个启动流程正在运行（.local-test/startup.lock），请等待其完成，勿重复双击 start-all.cmd') from None
        yield
    finally:
        if locked:
            try:
                fp.seek(0)
                if IS_WINDOWS: msvcrt.locking(fp.fileno(),msvcrt.LK_UNLCK,1)
                else:
                    import fcntl
                    fcntl.flock(fp.fileno(),fcntl.LOCK_UN)
            except OSError:
                pass
        fp.close()

def prepare_exploded_jar(jar_path, prefix):
    if not jar_path.is_file():
        raise RuntimeError(f'Missing runtime artifact: {jar_path}; please run mvn package first')
    h=hashlib.sha256()
    with jar_path.open('rb') as f:
        while True:
            chunk=f.read(65536)
            if not chunk: break
            h.update(chunk)
    digest=h.hexdigest()[:12]
    target=LOCAL/'runtime'/f'{prefix}-exploded'/digest
    marker=target/'.ready'
    if marker.is_file() and (target/'BOOT-INF/classes').is_dir():
        return target
    try:
        with zipfile.ZipFile(jar_path) as zf:
            names=[n for n in zf.namelist() if n.startswith('BOOT-INF/classes/') or n.startswith('BOOT-INF/lib/')]
            if not names: return None
            target.mkdir(parents=True,exist_ok=True)
            for name in names:
                out=(target/name).resolve()
                if not str(out).startswith(str(target.resolve())): continue
                if name.endswith('/'): out.mkdir(parents=True,exist_ok=True)
                else:
                    out.parent.mkdir(parents=True,exist_ok=True)
                    with zf.open(name) as src, out.open('wb') as dst:
                        shutil.copyfileobj(src,dst)
        marker.write_text(digest,encoding='utf-8')
        return target
    except Exception:
        return None

def tail_log(log_path, max_lines=15):
    try:
        lines=log_path.read_text(encoding='utf-8',errors='replace').splitlines()
        return '\n'.join(lines[-max_lines:])
    except Exception:
        return ''

def launch(key,command,environment):
    log=open(LOCAL/(key+'.log'),'ab',buffering=0)
    kwargs={'cwd':ROOT,'env':environment,'stdin':subprocess.DEVNULL,'stdout':log,'stderr':subprocess.STDOUT}
    if IS_WINDOWS: kwargs['creationflags']=subprocess.CREATE_NO_WINDOW
    else: kwargs['start_new_session']=True
    proc=subprocess.Popen(command,**kwargs)
    with PROCESS_LOCK:
        processes=load(LOCAL/'processes.json') if (LOCAL/'processes.json').exists() else {}
        processes[key]={'pid':proc.pid,'startedAt':stamp()};save(LOCAL/'processes.json',processes)
    return proc

def port_open(host,port):
    with socket.socket(socket.AF_INET,socket.SOCK_STREAM) as sock:
        sock.settimeout(0.5)
        return sock.connect_ex((host,port))==0

def stop_services(target='*'):
    reg=LOCAL/'processes.json'
    if not reg.exists(): return
    entries=load(reg)
    for name,info in list(entries.items()):
        if target!='*' and name!=target: continue
        pid=info.get('pid')
        if not pid: continue
        if IS_WINDOWS:
            subprocess.run(['taskkill','/PID',str(pid),'/F'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        else:
            try:
                cmdline_path=pathlib.Path(f'/proc/{pid}/cmdline')
                if cmdline_path.exists():
                    cmdline=cmdline_path.read_bytes().decode('utf-8',errors='ignore')
                    if str(ROOT) not in cmdline: continue
                os.kill(pid,signal.SIGTERM)
                print(f'Stopped owned service: {name} (PID {pid})')
            except ProcessLookupError:
                pass

def wait_health(url,token=None,proc=None,log_path=None):
    deadline=time.monotonic()+90
    while time.monotonic()<deadline:
        if proc is not None and proc.poll() is not None:
            snippet=tail_log(log_path) if log_path else ''
            detail=f'\n--- {log_path.name} tail ---\n{snippet}' if snippet else ''
            raise RuntimeError(f'Service process exited prematurely (code {proc.returncode}){detail}')
        try: return request(url,token=token,timeout=2)
        except Exception: time.sleep(0.3)
    raise RuntimeError('Service did not become ready; inspect .local-test logs')

def start_backend(provider='moonshot'):
    java=shutil.which('java'); jar=ROOT/'backend/target/airport-ai-app-1.0.0.jar'
    if not java: raise RuntimeError('Java 17+ is required on PATH')
    try:
        if request('http://127.0.0.1:8080/actuator/health',timeout=2).get('status')=='UP':
            print('Backend already healthy; use the profile switch action to restart it',flush=True);return
    except Exception: pass
    t0=time.monotonic()
    runtime=LOCAL/'runtime';runtime.mkdir(exist_ok=True)
    unpacked=prepare_exploded_jar(jar,'backend')
    environment=env()
    if provider=='fault': environment.update(PLANNING_MODEL_PROVIDER='external',PLANNING_MODEL_ENDPOINT='http://127.0.0.1:8099',PLANNING_MODEL_API_KEY='local-fixture')
    else: environment['PLANNING_MODEL_PROVIDER']='moonshot'
    jvm_flags=[java,'-Xms256m','-Xmx512m','-XX:+UseG1GC','-XX:+TieredCompilation','-XX:TieredStopAtLevel=1','-Xshare:auto','-Dspring.jmx.enabled=false','-Dspring.main.banner-mode=off']
    if unpacked is not None:
        cp=f"{unpacked/'BOOT-INF/classes'}{os.pathsep}{unpacked/'BOOT-INF/lib/*'}"
        cmd=jvm_flags+['-cp',cp,'com.airport.ai.AirportAiApplication']
    else:
        runnable=runtime/'backend.jar';shutil.copy2(jar,runnable)
        cmd=jvm_flags+['-jar',str(runnable)]
    proc=launch('backend',cmd,environment)
    health=wait_health('http://127.0.0.1:8080/actuator/health',proc=proc,log_path=LOCAL/'backend.log')
    print(f"Backend health: {health.get('status')} ({time.monotonic()-t0:.1f}s)",flush=True)

def start_simulator(device,token,agent=None):
    port=int(device['accessEndpoint'].rsplit(':',1)[1]); environment=env()
    try:
        result=request(device['accessEndpoint']+'/device-api/v1/health?nonce=local-preparation',token=token,timeout=2)
        if result['deviceCode']==device['deviceCode']: return
        raise RuntimeError('Simulator port already occupied by another identity')
    except urllib.error.URLError: pass
    environment.update(SIMULATOR_PORT=str(port),SIMULATOR_DEVICE_CODE=device['deviceCode'],SIMULATED_DEVICE_TYPE=device['simulatedDeviceType'],
        SIMULATOR_DEVICE_TOKEN=token,SIMULATOR_X=str(device['positionX']),SIMULATOR_Y=str(device['positionY']),SIMULATOR_ZONE=device['areaCode'],
        SIMULATOR_HEARTBEAT_INTERVAL_SECONDS='5',SIMULATOR_EXECUTION_DELAY_MS='1000',SIMULATOR_MIN_ROUTE_DURATION_MS='5500')
    if device['simulatedDeviceType']=='BAGGAGE_SCANNER':
        environment.update(SIMULATOR_BAGGAGE_LENGTH_CM='80',SIMULATOR_BAGGAGE_WIDTH_CM='55',SIMULATOR_BAGGAGE_HEIGHT_CM='35',SIMULATOR_BAGGAGE_WEIGHT_KG='35')
    if agent:
        environment['SIMULATOR_AGENT_CODE']=agent
        environment['SIMULATOR_REPORT_URL']='http://127.0.0.1:8080/device-api/v1/agents/'+agent+'/report'
    sim_jar=ROOT/'simulator/target/device-simulator-runtime.jar'
    unpacked=prepare_exploded_jar(sim_jar,'simulator')
    jvm_flags=[shutil.which('java'),'-Xms32m','-Xmx128m','-XX:MaxMetaspaceSize=96m','-XX:+UseSerialGC','-XX:+TieredCompilation','-XX:TieredStopAtLevel=1','-Xshare:auto','-Dspring.jmx.enabled=false','-Dspring.main.banner-mode=off']
    if unpacked is not None:
        cp=f"{unpacked/'BOOT-INF/classes'}{os.pathsep}{unpacked/'BOOT-INF/lib/*'}"
        cmd=jvm_flags+['-cp',cp,'com.airport.ai.simulator.SimulatorFastMain']
    else:
        cmd=jvm_flags+['-jar',str(sim_jar)]
    proc=launch(device['deviceCode'],cmd,environment)
    wait_health(device['accessEndpoint']+'/device-api/v1/health?nonce=local-preparation',token,proc=proc,log_path=LOCAL/(device['deviceCode']+'.log'))

def wait_auto_onboarding(api, code):
    """Do not rotate or launch a second process while the backend owns startup."""
    deadline=time.monotonic()+150
    while time.monotonic()<deadline:
        state=api('/devices/'+code).get('onboardingStatus','MANUAL')
        if state not in ('PENDING','STARTING','CONNECTING','BINDING'): return
        time.sleep(0.3)
    raise RuntimeError(code+' automatic onboarding did not finish; inspect device onboarding status')

def configure():
    api=API(); values=secrets(); evidence={'recordedAt':stamp(),'configurationRole':api.role,'devices':[],'baselines':[]}
    current={d['deviceCode']:d for d in api('/devices?page=1&size=100')['content']}
    agents={a['deviceCode']:a['agentId'] for a in api('/device-agents?page=1&size=100')['content']}
    for device in load(FIXTURES/'devices.json'):
        code=device['deviceCode']
        if code not in current: api('/devices','POST',{k:v for k,v in device.items() if k!='capabilities'})
        wait_auto_onboarding(api,code)
        if code not in values:
            values[code]=api('/devices/'+code+'/device-token/rotate','POST')['accessToken']; store_secrets(values)
            wait_auto_onboarding(api,code)
        start_simulator(device,values[code],agents.get(code))
        connection=api('/devices/'+code+'/connection-test','POST')
        if connection.get('result')!='PASSED': raise RuntimeError(code+' connection test failed')
        if code not in agents: agents[code]=api('/device-agents','POST',{'deviceCode':code})['agentId']
        # Binding is idempotent and makes recovery after a process restart deterministic.
        request(device['accessEndpoint']+'/device-api/v1/agents/'+agents[code]+'/binding','POST',{
            'deviceCode':code,'agentCode':agents[code],'reportUrl':'http://127.0.0.1:8080/device-api/v1/agents/'+agents[code]+'/report',
            'heartbeatIntervalSeconds':5,'heartbeatTimeoutSeconds':30},values[code])
        request(device['accessEndpoint']+'/device-api/v1/control/online?value=true','POST',token=values[code])
        deadline=time.monotonic()+25
        while time.monotonic()<deadline:
            online=next(a for a in api('/device-agents?page=1&size=100')['content'] if a['deviceCode']==code)
            if online['onlineStatus']=='ONLINE': break
            time.sleep(1)
        else: raise RuntimeError(code+' did not report a heartbeat after binding')
        existing={c['capabilityCode']:c for c in api('/devices/'+code+'/capabilities')}
        tested=[]
        for capability in device['capabilities']:
            cap=capability['capabilityCode']; path='/devices/'+code+'/capabilities'
            if cap not in existing: api(path,'POST',capability)
            result=api(path+'/'+cap+'/test','POST')
            if result['capabilityStatus']!='TESTED_PASSED': raise RuntimeError(code+'/'+cap+' failed actual device test: '+str(result.get('testResult')))
            api(path+'/'+cap+'/status','POST',{'status':'ENABLED'})
            tested.append({'capabilityType':cap,'result':result['capabilityStatus'],'testResult':result.get('testResult')})
        evidence['devices'].append({'deviceCode':code,'simulatedDeviceType':device['simulatedDeviceType'],'agentId':agents[code],'connection':connection,'capabilities':tested})
        save(EVIDENCE/'20261022-environment-preparation.json',evidence)
        print(code+': connected, bound, '+str(len(tested))+' actual capability tests passed',flush=True)
    for fixture in load(FIXTURES/'baselines.json'):
        template=next(t for t in api('/baseline-templates') if t['templateIntent']==fixture['taskFamily'] and t['isPreset'])
        body={k:fixture[k] for k in ['inputParams','steps']}
        template=api('/baseline-templates/'+str(template['id']),'PUT',body)
        result=run_baseline(api,template,fixture,agents)
        if result['result']!='SUCCESS': raise RuntimeError(template['templateName']+' actual dry run failed')
        api('/baseline-templates/'+str(template['id'])+'/enable','POST')
        evidence['baselines'].append({'templateId':template['id'],'templateName':template['templateName'],'version':template['templateVersion'],'status':'ENABLED','trial':result})
        print(template['templateName']+': actual dry run passed and enabled',flush=True)
    save(EVIDENCE/'20261022-environment-preparation.json',evidence)

def run_baseline(api,template,fixture,agents,timeout=100):
    inputs={p['name']:p.get('defaultValue') for p in fixture['inputParams']}
    result=api('/baseline-templates/'+str(template['id'])+'/dry-run','POST',{'inputParams':inputs,
        'simulatedDevices':[{'stepSeq':i+1,'agentId':agents[code]} for i,code in enumerate(fixture['devices'])]})
    deadline=time.monotonic()+timeout
    while result['result']=='RUNNING' and time.monotonic()<deadline:
        time.sleep(1);result=api(f"/baseline-templates/{template['id']}/dry-runs/{result['taskId']}")
    return result

def control(code,mode):
    device=next(d for d in load(FIXTURES/'devices.json') if d['deviceCode']==code)
    token=secrets()[code]; endpoint=device['accessEndpoint']+'/device-api/v1/control/'
    if mode in ('offline','online'): return request(endpoint+'online?value='+str(mode=='online').lower(),'POST',token=token)
    if mode in ('silent','heartbeat'): return request(endpoint+'heartbeat?value='+str(mode=='heartbeat').lower(),'POST',token=token)
    if mode.startswith('delay:'): return request(endpoint+'delay?milliseconds='+mode.split(':')[1],'POST',token=token)
    return request(endpoint+'scenario','POST',{'scenarioResult':mode.upper()},token)

def list_all_pages(api, path):
    items=[]; page=1
    while True:
        res=api(f'{path}?page={page}&size=100')
        content=res.get('content',[]) if isinstance(res,dict) else []
        items.extend(content)
        total_pages=res.get('totalPages',1) if isinstance(res,dict) else 1
        if page>=total_pages or not content: break
        page+=1
    return items

def start_all_simulators():
    t0=time.monotonic()
    sim_jar=ROOT/'simulator/target/device-simulator-runtime.jar'
    if sim_jar.is_file():
        prepare_exploded_jar(sim_jar,'simulator')
    api=API()
    agents={a['deviceCode']:a['agentId'] for a in list_all_pages(api,'/device-agents')}
    values=secrets()
    fixtures={d['deviceCode']:d for d in load(FIXTURES/'devices.json')}
    devices=[d for d in list_all_pages(api,'/devices') if d.get('isSimulator') and d.get('deviceStatus')=='ACTIVE']
    fixture_jobs=[]
    pending_codes=[]
    ready_count=0
    total=len(devices)
    for d in devices:
        code=d['deviceCode']
        if code in fixtures and code in values:
            fixture_jobs.append(code)
            continue
        if d.get('onlineStatus')=='ONLINE':
            ready_count+=1
            print(f'[{ready_count}/{total}] {code}: already online',flush=True)
            continue
        try:
            if d.get('onboardingStatus') not in ('PENDING','STARTING','CONNECTING','BINDING'):
                try:
                    api(f'/devices/{code}/onboarding/retry','POST')
                except RuntimeError as retry_ex:
                    if 'HTTP 409' not in str(retry_ex):
                        api(f'/devices/{code}/device-token/rotate','POST')
            pending_codes.append(code)
        except urllib.error.URLError as conn_ex:
            snippet=tail_log(LOCAL/'backend.log')
            detail=f'\n--- backend.log tail ---\n{snippet}' if snippet else ''
            raise RuntimeError(f'Backend (http://127.0.0.1:8080) stopped responding while starting {code}: {conn_ex}{detail}') from None
        except Exception as ex:
            print(f'{code}: start skipped/failed ({ex})',file=sys.stderr,flush=True)

    if fixture_jobs:
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            futs={pool.submit(start_simulator,fixtures[c],values[c],agents.get(c)):c for c in fixture_jobs}
            for fut in concurrent.futures.as_completed(futs):
                code=futs[fut]
                fut.result()
                ready_count+=1
                print(f'[{ready_count}/{total}] {code}: started (fixture)',flush=True)

    if pending_codes:
        remaining=set(pending_codes)
        failed_codes=[]
        deadline=time.monotonic()+180
        while remaining and time.monotonic()<deadline:
            try:
                snapshot={d['deviceCode']:d for d in list_all_pages(api,'/devices')}
            except urllib.error.URLError as conn_ex:
                snippet=tail_log(LOCAL/'backend.log')
                detail=f'\n--- backend.log tail ---\n{snippet}' if snippet else ''
                raise RuntimeError(f'Backend (http://127.0.0.1:8080) disconnected while waiting for simulators: {conn_ex}{detail}') from None
            finished=[]
            for code in list(remaining):
                info=snapshot.get(code,{})
                ob_state=info.get('onboardingStatus','MANUAL')
                online=info.get('onlineStatus')=='ONLINE'
                if online and ob_state not in ('PENDING','STARTING','CONNECTING','BINDING'):
                    finished.append((code,'READY',None))
                elif ob_state=='FAILED':
                    finished.append((code,'FAILED',info.get('onboardingMessage','onboarding failed')))
            for code,outcome,msg in finished:
                remaining.discard(code)
                if outcome=='READY':
                    ready_count+=1
                    print(f'[{ready_count}/{total}] {code}: started via backend onboarding ({time.monotonic()-t0:.1f}s)',flush=True)
                else:
                    failed_codes.append(code)
                    print(f'{code}: onboarding failed ({msg})',file=sys.stderr,flush=True)
            if remaining:
                time.sleep(0.4)
        if remaining:
            print(f'Warning: simulators still onboarding after timeout: {sorted(remaining)}',file=sys.stderr,flush=True)
        if failed_codes and ready_count==0:
            raise RuntimeError(f'All simulator onboardings failed ({len(failed_codes)} failed)')
    print(f'Simulators ready: {ready_count}/{total} online in {time.monotonic()-t0:.1f}s',flush=True)

def status():
    api=API(); devices=api('/devices?page=1&size=100'); agents=api('/device-agents?page=1&size=100')
    summary={'recordedAt':stamp(),'devices':devices,'agents':agents,'templates':api('/baseline-templates')}
    save(EVIDENCE/'20261022-environment-status.json',summary)
    print(json.dumps({'devices':len(devices['content']),'agents':[{k:a[k] for k in ['agentId','deviceCode','onlineStatus','workStatus']} for a in agents['content']],
        'baselines':[{k:t[k] for k in ['id','templateName','templateStatus','templateVersion']} for t in summary['templates']]},ensure_ascii=False,indent=2))

def find_node():
    environment=env()
    if environment.get('NODE_BIN') and pathlib.Path(environment['NODE_BIN']).exists():
        return environment['NODE_BIN']
    found=shutil.which('node')
    if found: return found
    if IS_WINDOWS:
        win_node=pathlib.Path.home()/'.cache/codex-runtimes/codex-primary-runtime/dependencies/node/bin/node.exe'
        return str(win_node) if win_node.exists() else None
    candidates=[pathlib.Path('/usr/local/bin/node'),pathlib.Path('/usr/bin/node'),pathlib.Path('/usr/local/node/bin/node'),pathlib.Path('/opt/node/bin/node')]
    nvm_dir=pathlib.Path.home()/'.nvm/versions/node'
    if nvm_dir.exists():
        candidates.extend(sorted(nvm_dir.glob('*/bin/node'),reverse=True))
    for c in candidates:
        if c.exists(): return str(c)
    return None

def start_frontend():
    if port_open('127.0.0.1',5173):
        print('Frontend already listening on http://127.0.0.1:5173')
        return
    node=find_node()
    if not node: raise RuntimeError('Node.js is required on PATH (or set NODE_BIN) to start frontend')
    vite_js=ROOT/'frontend/node_modules/vite/bin/vite.js'
    if not vite_js.exists(): raise RuntimeError('frontend/node_modules missing; run: cd frontend && npm install')
    host=os.environ.get('FRONTEND_HOST','127.0.0.1' if IS_WINDOWS else '0.0.0.0')
    launch('frontend',[node,str(vite_js),str(ROOT/'frontend'),'--host',host,'--port','5173','--strictPort'],env())
    deadline=time.monotonic()+30
    while time.monotonic()<deadline:
        if port_open('127.0.0.1',5173):
            print(f'Frontend listening on http://{host}:5173')
            return
        time.sleep(0.5)
    raise RuntimeError('Frontend did not become ready; inspect .local-test/frontend.log')

if __name__=='__main__':
    parser=argparse.ArgumentParser(); parser.add_argument('action',choices=['configure','backend','start','start-all','stop','status','fault','frontend','model-fixture']);parser.add_argument('device',nargs='?');parser.add_argument('mode',nargs='?');parser.add_argument('--provider',choices=['moonshot','fault'],default='moonshot');args=parser.parse_args()
    try:
        if args.action=='configure': configure()
        elif args.action=='backend':
            with startup_lock(): start_backend(args.provider)
        elif args.action=='frontend': start_frontend()
        elif args.action=='model-fixture': launch('planning-fixture',[sys.executable,'-X','utf8',str(ROOT/'scripts/planning-fault-server.py')],env())
        elif args.action=='status': status()
        elif args.action=='stop': stop_services(args.device or '*')
        elif args.action=='fault': print(control(args.device,args.mode))
        elif args.action=='start':
            with startup_lock(): start_all_simulators()
        elif args.action=='start-all':
            with startup_lock():
                total_t0=time.monotonic()
                sim_jar=ROOT/'simulator/target/device-simulator-runtime.jar'
                with concurrent.futures.ThreadPoolExecutor(max_workers=3) as boot_pool:
                    fe_fut=boot_pool.submit(start_frontend)
                    sim_unpack_fut=boot_pool.submit(prepare_exploded_jar,sim_jar,'simulator') if sim_jar.is_file() else None
                    be_fut=boot_pool.submit(start_backend,args.provider)
                    be_fut.result()
                    if sim_unpack_fut is not None: sim_unpack_fut.result()
                    start_all_simulators()
                    fe_fut.result()
                print(f'All services ready in {time.monotonic()-total_t0:.1f}s: Frontend http://127.0.0.1:5173 | Backend http://127.0.0.1:8080 | All active simulators started',flush=True)
    except Exception as ex:
        print('Preparation stopped: '+str(ex),file=sys.stderr);sys.exit(1)
