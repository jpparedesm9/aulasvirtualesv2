import os,sys,time,subprocess
PM=1282
out=open(sys.argv[1],'w'); out.write('t,total,idle,fpm,pm_children,nginx,node,sessions,xact,blks_hit,blks_read,tup_ret,tup_ins,tup_upd\n')
def jif(p):
    s=open(f'/proc/{p}/stat').read(); f=s[s.rindex(')')+2:].split(); return int(f[11])+int(f[12]), int(f[13])+int(f[14])
def grp():
    g={'fpm':0,'nginx':0,'node':0}
    for p in os.listdir('/proc'):
        if not p.isdigit(): continue
        try:
            s=open(f'/proc/{p}/stat').read(); comm=s[s.index('(')+1:s.rindex(')')]; f=s[s.rindex(')')+2:].split(); j=int(f[11])+int(f[12])
            k='fpm' if comm.startswith('php-fpm') else 'nginx' if comm.startswith('nginx') else 'node' if comm=='node' else None
            if k: g[k]+=j
        except Exception: pass
    return g
while os.path.exists('/tmp/claude-0/mon.run'):
    c=open('/proc/stat').readline().split()[1:]; tot=sum(map(int,c[:8])); idle=int(c[3])+int(c[4])
    g=grp(); ch=jif(PM)[1]
    q=subprocess.run(['psql','-h','127.0.0.1','-U','moodle','moodle','-At','-F',',','-c',"select sessions,xact_commit+xact_rollback,blks_hit,blks_read,tup_returned,tup_inserted,tup_updated from pg_stat_database where datname='moodle'"],env={**os.environ,'PGPASSWORD':'moodle'},capture_output=True,text=True).stdout.strip()
    out.write(f"{time.time():.1f},{tot},{idle},{g['fpm']},{ch},{g['nginx']},{g['node']},{q}\n"); out.flush(); time.sleep(2)
