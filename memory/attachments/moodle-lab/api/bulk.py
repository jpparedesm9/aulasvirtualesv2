#!/usr/bin/env python3
"""Pruebas de POST masivo: N usuarios en una sola llamada y N valores en core_user_get_users_by_field (límite max_input_vars)."""
import json, sys, time, urllib.parse, urllib.request
BASE='http://localhost:8080/webservice/rest/server.php'
tok=json.load(open(__import__('os').path.dirname(__file__)+'/tokens.local.json'))['tokens']['admin']
def call(fn, params, tok=tok):
    data=urllib.parse.urlencode({'wstoken':tok,'wsfunction':fn,'moodlewsrestformat':'json',**params}).encode()
    t=time.time(); r=urllib.request.urlopen(urllib.request.Request(BASE,data)); b=r.read(); return time.time()-t, r.status, len(data), len(b), b[:300].decode()
if __name__=='__main__':
    mode=sys.argv[1]; n=int(sys.argv[2])
    if mode=='byfield':
        p={'field':'id',**{f'values[{i}]':str(2000+i) for i in range(n)}}
        print(n, 'values ->', call('core_user_get_users_by_field', p))
    elif mode=='create':
        tag=str(int(time.time()))
        p={}
        for i in range(n):
            p.update({f'users[{i}][username]':f'ws_bulk_{tag}_{i}',f'users[{i}][password]':'Pass1234!x',f'users[{i}][firstname]':'Bulk',f'users[{i}][lastname]':f'U{i}',f'users[{i}][email]':f'ws_bulk_{tag}_{i}@example.com'})
        r=call('core_user_create_users',p); print(n,'users ->',r[:4], r[4][:120])
        ids=[u['id'] for u in json.loads(urllib.request.urlopen(urllib.request.Request(BASE,urllib.parse.urlencode({'wstoken':tok,'wsfunction':'core_user_get_users_by_field','moodlewsrestformat':'json','field':'username',**{f'values[{i}]':f'ws_bulk_{tag}_{i}' for i in range(n)}}).encode())).read())]
        cid=json.load(open(__import__('os').path.dirname(__file__)+'/tokens.local.json'))['courseid']
        p={}
        for i,u in enumerate(ids): p.update({f'enrolments[{i}][roleid]':'5',f'enrolments[{i}][userid]':str(u),f'enrolments[{i}][courseid]':str(cid)})
        print(n,'enrolments ->', call('enrol_manual_enrol_users',p)[:4])
