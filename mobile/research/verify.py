"""Regression run, local only. Takes original WHOOP ZIP and RITM-WHOOP-models.zip."""
import csv, datetime as dt, io, sys, zipfile, subprocess, tempfile, shutil
from collections import defaultdict
from pathlib import Path
root=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(root/'lab'))
from pack import generate
def read(z,name):
    return list(csv.DictReader(io.StringIO(z.read(name+'.csv').decode('utf-8-sig'))))
def stamp(value):
    return dt.datetime.fromisoformat(value)
def minute(value):
    t=stamp(value)
    return t.hour*60+t.minute
def replay(archive,models,classes):
    with zipfile.ZipFile(archive) as z:
        rows=sorted(read(z,'physiological_cycles'),key=lambda r:r['Cycle start time'])
        events=defaultdict(list)
        for r in read(z,'workouts'):
            mins=float(r['Duration (min)'])
            zones=[mins*float(r[f'HR Zone {k} %'])/100 for k in range(1,6)]
            events[r['Cycle start time']].append([mins,r['Average HR (bpm)'],r['Max HR (bpm)'],*zones])
    lines=[]
    for r in rows:
        start=r['Cycle start time']
        for w in events[start]: lines.append(','.join(map(str,w)))
        t=r['Wake onset']
        n=[stamp(t).date().toordinal(),minute(r['Sleep onset']),minute(t),r['Asleep duration (min)'],
           r['In bed duration (min)'],r['Heart rate variability (ms)'],r['Resting heart rate (bpm)']] if t else [-1]*7
        hrs=(stamp(r['Cycle end time'])-stamp(start)).total_seconds()/3600 if r['Cycle end time'] else 0
        lines.append(','.join(map(str,n+[r['Average HR (bpm)'] or 0,r['Max HR (bpm)'] or 0,hrs])))
    result=subprocess.run(['java','-cp',str(classes),'local.wearable.tracker.Replay'],input='\n'.join(lines),
                          text=True,stdout=subprocess.PIPE,check=True).stdout.splitlines()
    assert len(result)==len(rows)
    with zipfile.ZipFile(models) as z: ref=read(z,'test')
    lookup={r['Cycle start time']:j for j,r in enumerate(rows)}
    for k,(name,target) in enumerate(zip(('sleep','recovery','workout','daily'),('sleep','recovery','load','load'))):
        errors=[]; mismatches=[]
        for r in ref:
            i=lookup[r['start']]
            val=result[i].split(',')[k]; expected=r['pred_'+name]
            if val=='null' and not expected: continue
            if not expected or val=='null' or float(val)!=float(expected):mismatches.append(i)
            if val!='null' and expected: errors.append(abs(float(val)-float(r[target])))
        print(name,len(errors),'MAE',round(sum(errors)/len(errors),4),'mismatch',mismatches)
        assert not mismatches
if __name__=='__main__':
    with tempfile.TemporaryDirectory() as tmp:
        path=Path(tmp)
        generate(sys.argv[2],path/'ModelData.java')
        compiler=['javac'] if shutil.which('javac') else ['java','-m','jdk.compiler/com.sun.tools.javac.Main']
        subprocess.run([*compiler,'-source','8','-target','8','-Xlint:-options','-d',tmp,str(path/'ModelData.java'),
                        *map(str,sorted((root/'lab').glob('*.java'))),*map(str,sorted((root/'labtest').glob('*.java')))],check=True)
        if (root/'labtest/SignalTest.java').exists():subprocess.run(['java','-cp',tmp,'local.wearable.tracker.SignalTest'],check=True)
        replay(sys.argv[1],sys.argv[2],path)
