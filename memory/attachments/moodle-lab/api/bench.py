#!/usr/bin/env python3
"""Latencia (N repeticiones secuenciales) de funciones WS de lectura/escritura ligera. Salida: tabla markdown."""
import json, os, statistics as st, time, urllib.parse, urllib.request
BASE='http://localhost:8080/webservice/rest/server.php'
T=json.load(open(os.path.dirname(os.path.abspath(__file__))+'/tokens.local.json')); CID=T['courseid']; tk=T['tokens']
def call(tok, fn, p):
    data=urllib.parse.urlencode({'wstoken':tok,'wsfunction':fn,'moodlewsrestformat':'json',**p}).encode()
    t=time.perf_counter(); b=urllib.request.urlopen(urllib.request.Request(BASE,data)).read(); return (time.perf_counter()-t)*1000, len(b)
cases=[('core_webservice_get_site_info','student1',{}),('core_course_get_courses (opts ids)','admin',{'options[ids][0]':CID}),
 ('core_course_get_contents','admin',{'courseid':CID}),('core_enrol_get_enrolled_users (35 users)','admin',{'courseid':CID}),
 ('core_enrol_get_users_courses','student1',{'userid':T['student1id']}),('mod_quiz_get_quizzes_by_courses','student1',{'courseids[0]':CID}),
 ('gradereport_user_get_grade_items','admin',{'courseid':CID,'userid':T['student1id']}),('core_calendar_get_calendar_monthly_view','student1',{'year':2026,'month':10,'courseid':CID}),
 ('mod_forum_get_forum_discussions','student1',{'forumid':15}),('tool_mobile_get_public_config','student1',{}),
 ('core_message_send_instant_messages (write)','student1',{'messages[0][touserid]':T['teacherid'],'messages[0][text]':'bench'}),
 ('mod_forum_add_discussion (write)','student1',{'forumid':15,'subject':'bench','message':'bench'})]
N=int(os.environ.get('N',15)); print('| Función | usuario | p50 ms | p95 ms | bytes |\n|---|---|---|---|---|')
for fn,u,p in cases:
    r=[call(tk[u],fn.split(' ')[0],p) for _ in range(N)]; ts=sorted(x[0] for x in r)
    print(f'| `{fn}` | {u} | {st.median(ts):.0f} | {ts[int(len(ts)*0.95)-1]:.0f} | {r[0][1]} |')
