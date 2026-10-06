#!/usr/bin/env python3
"""Flujo completo de intento de quiz por WS como lo haría una app: parsea el HTML de cada pregunta (inputs name=..., sequencecheck).
Uso: quiz_flow.py <token> <quizid> [repeticiones]. Imprime latencia/bytes de cada paso."""
import sys, re, json, time, urllib.parse, urllib.request, random
BASE='http://localhost:8080/webservice/rest/server.php'
def ws(tok, fn, **p):
    flat={}
    def f(k,v):
        if isinstance(v,dict):
            for a,b in v.items(): f(f'{k}[{a}]',b)
        elif isinstance(v,list):
            for i,b in enumerate(v): f(f'{k}[{i}]',b)
        else: flat[k]=v
    for k,v in p.items(): f(k,v)
    data=urllib.parse.urlencode({'wstoken':tok,'wsfunction':fn,'moodlewsrestformat':'json',**flat}).encode()
    t=time.time(); b=urllib.request.urlopen(urllib.request.Request(BASE,data)).read(); dt=time.time()-t
    return json.loads(b), dt, len(b)
def main(tok, quizid, reps=1):
    for r in range(reps):
        log=[]
        d,dt,n=ws(tok,'mod_quiz_start_attempt',quizid=quizid); log.append(('start_attempt',dt,n))
        if 'exception' in d: print(d); return
        att=d['attempt']['id']; page=0; answers=[]
        while page!=-1:
            d,dt,n=ws(tok,'mod_quiz_get_attempt_data',attemptid=att,page=page); log.append((f'get_attempt_data p{page}',dt,n))
            for q in d['questions']:
                names=dict(re.findall(r'<input type="hidden" name="([^"]*:sequencecheck)" value="(\d+)"',q['html']))
                for k,v in names.items(): answers.append({'name':k,'value':v})
                radios=re.findall(r'<input type="radio" name="([^"]+)" value="(\d+)"',q['html'])
                if radios:
                    nm=radios[0][0]; answers.append({'name':nm,'value':random.choice([v for n_,v in radios if n_==nm])})
            if page < d['nextpage'] and d['nextpage']!=-1 and random.random()<2:
                ans,dt,n=ws(tok,'mod_quiz_save_attempt',attemptid=att,data=answers[-2:] if len(answers)>=2 else answers); log.append(('save_attempt',dt,n))
            page=d['nextpage']
        d,dt,n=ws(tok,'mod_quiz_process_attempt',attemptid=att,finishattempt=1,data=answers); log.append(('process_attempt(finish)',dt,n))
        print(f'attempt {att} ->',d)
        for s,dt,n in log: print(f'  {s:28s} {dt*1000:7.1f} ms {n:7d} B')
if __name__=='__main__': main(sys.argv[1], int(sys.argv[2]), int(sys.argv[3]) if len(sys.argv)>3 else 1)
