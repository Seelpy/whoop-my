"""Offline evaluation on WHOOP export. Run: python ritm_benchmark.py path/to/export.zip output_directory
Requires Python 3.11, numpy, scipy, pandas and scikit-learn. No network. Outputs contain personal data.
"""
import sys,zipfile,hashlib,json
from pathlib import Path
import numpy as np
import pandas as pd
from sklearn.ensemble import ExtraTreesRegressor,GradientBoostingRegressor
from sklearn.linear_model import Ridge
from sklearn.pipeline import make_pipeline
from sklearn.preprocessing import StandardScaler
from sklearn.impute import SimpleImputer
from sklearn.metrics import mean_absolute_error
from scipy.stats import spearmanr
from sklearn import __version__ as sklearn_version
from datetime import timedelta
SEED=731
CUT=pd.Timestamp('2026-10-01')
FOLDS=pd.to_datetime(['2026-05-01','2026-06-01','2026-07-01','2026-08-01','2026-09-01','2026-10-01'])
def read(path):
    with zipfile.ZipFile(path) as z:
        def table(n):return pd.read_csv(z.open(n+'.csv'),encoding='utf-8-sig')
        c=table('physiological_cycles').sort_values('Cycle start time').reset_index(drop=True)
        s=table('sleeps')
        w=table('workouts').sort_values('Workout start time')
    assert c['Cycle start time'].is_unique and c['Cycle timezone'].nunique()==1
    assert w['Cycle start time'].isin(c['Cycle start time']).all()
    assert not (w['Workout start time']<w['Workout end time'].shift()).any()
    assert s[~s.Nap].set_index('Cycle start time')['Asleep duration (min)'].to_dict()==c.dropna(subset=['Wake onset']).set_index('Cycle start time')['Asleep duration (min)'].to_dict()
    dur=w['Duration (min)']
    for i in range(1,6):w[f'z{i}']=dur*w[f'HR Zone {i} %']/100
    w['total']=dur
    w['events']=1
    w['peak']=w['Max HR (bpm)']
    w['weighted']=dur*w['Average HR (bpm)']
    w['hard']=w.z3+w.z4+w.z5
    w['dose']=sum(w[f'z{i}']*i for i in range(1,6))
    ag=w.groupby('Cycle start time').agg({**{k:'sum' for k in ['events','total','weighted','z1','z2','z3','z4','z5','hard','dose']},'peak':'max'})
    df=c[['Cycle start time','Cycle end time','Sleep onset','Wake onset','Asleep duration (min)','In bed duration (min)','Resting heart rate (bpm)','Heart rate variability (ms)','Respiratory rate (rpm)','Skin temp (celsius)','Blood oxygen %','Average HR (bpm)','Max HR (bpm)']].copy()
    df.columns=['start','end','bed','wake','mins','inbed','pulse','hrv','resp','temp','spo','meanhr','maxhr']
    df=df.join(ag,on='start')
    df[ag.columns]=df[ag.columns].fillna(0)
    for k in ['start','end','bed','wake']:df[k]=pd.to_datetime(df[k])
    assert df.wake.dropna().dt.date.is_unique
    assert (df.wake.dropna().is_monotonic_increasing)
    df['closed']=df.end.notna()
    df['train']=(df.start<CUT)&(df.end<=CUT)
    df['test']=(df.start>=CUT)&df.closed
    y=c[['Sleep performance %','Recovery score %','Day Strain']].copy()
    y.columns=['sleep','recovery','load']
    return df,y,dict(cycles=len(c),sessions=len(w),naps=int(s.Nap.sum()),nights=int((~s.Nap).sum()),closed=int(df.closed.sum()),train=int(df.train.sum()),test=int(df.test.sum()))
def feats(x):
    # All lags below use earlier wake dates, never scores, future observations, or adjacent targets.
    p=x[['mins','inbed','hrv','pulse','temp','resp','spo']].copy()
    p['eff']=100*x.mins/x.inbed
    p['sat']=np.minimum(x.mins/480,1)
    p['deficit']=np.maximum(480-x.mins,0)
    p['awake']=x.inbed-x.mins
    p['hrvlog']=np.log(x.hrv)
    for i,row in x[x.wake.notna()].iterrows():
        past=x[(x.index<i)&(x.wake.dt.normalize()<row.wake.normalize())]
        for n in [4,7,14,28]:
            hist=past[past.wake.dt.normalize()>=row.wake.normalize()-pd.Timedelta(days=n)]
            if n==28:p.loc[i,'base']=len(hist)
            if hist.empty:continue
            for key in ['hrv','pulse','resp','temp','spo']:
                if n==4:continue
                med=hist[key].median()
                p.loc[i,key+str(n)]=row[key]-med
                if n==28:
                    p.loc[i,key+'med']=med
                    p.loc[i,key+'ratio']=row[key]/med
                    p.loc[i,key+'z']=(row[key]-hist[key].mean())/max(hist[key].std(),.01)
            p.loc[i,f'debt{n}']=np.maximum(480-hist.mins,0).mean()
            p.loc[i,f'prior{n}']=hist.mins.mean()
            for k in ('wake','bed'):
                dt=hist[k].dt.hour*60+hist[k].dt.minute-(row[k].hour*60+row[k].minute)
                delta=np.abs((dt+720)%1440-720)
                p.loc[i,k+str(n)]=np.minimum(delta,360).mean()
        last=pd.concat([past.tail(3),x.loc[[i]]])
        for k in ['wake','bed']:
            angles=(last[k].dt.hour*60+last[k].dt.minute)*np.pi/720
            p.loc[i,'spread'+k]=np.abs(np.exp(1j*angles).mean())
    p['oldSleep']=np.where(x.mins<480,np.minimum(99,np.floor(x.mins*100/480+.5)),np.where(x.mins.notna(),100,np.nan))
    p['oldRecovery']=np.floor(30*p.sat+45*np.clip(.7+1.5*np.log(p.hrvratio),0,1)+25*np.clip(.7-3*(p.pulseratio-1),0,1)+.5).where(p.base>=7)
    p['oldLoad']=(np.floor(210*(1-np.exp(-x.dose/150))+.5)/10).where(x.events>0)
    for k in ['events','total','z1','z2','z3','z4','z5','hard','dose','peak','meanhr','maxhr']:p[k]=x[k]
    p['sessionAvg']=(x.weighted/x.total).fillna(0)
    p['logdose']=np.log1p(x.dose)
    p['logtime']=np.log1p(x.total)
    p['sqrtDose']=np.sqrt(x.dose)
    p['sqrtTime']=np.sqrt(x.total)
    p['hours']=(x.end-x.start).dt.total_seconds()/3600
    p['ctrMax']=np.maximum(x.maxhr-115,0)
    p['dayPeak']=np.maximum(x.maxhr-x.meanhr,0)
    p['effort']=np.maximum(p.sessionAvg-85,0)*x.total
    return p.replace([np.inf,-np.inf],np.nan)

def specs():
    timing=['bed4','wake4','bed7','wake7','spreadwake','spreadbed','prior7','debt4','debt7']
    sleep=['mins','sat','eff','awake','inbed']+timing
    rec=['mins','sat','hrv','pulse','hrvlog','hrv28','pulse28','hrvratio','pulseratio','hrv7','pulse7','hrv14','pulse14','hrvz','pulsez']
    workout=['total','events','z1','z2','z3','z4','z5','hard','dose','logdose','logtime','sqrtDose','sqrtTime','peak','sessionAvg','effort']
    daily=['meanhr','maxhr','dayPeak','ctrMax','hours']
    return {'sleep':('sleep',['mins','inbed'],[sleep[:5],sleep,sleep+['hrv28','pulse28','resp28']]),
            'recovery':('recovery',['mins','hrv','pulse'],[rec[:9],rec,rec+['eff','awake','debt7','prior7','bed4','wake4']]),
            'extra':('recovery',['mins','hrv','pulse'],[rec+['eff','temp28','resp28','spo28','temp','resp','spo','respz','tempratio','prior7']]),
            'workout':('load',['total'],[workout[:13],workout]),
            'daily':('load',daily,[daily,daily+workout[:13],daily+workout])}
def model(method):
    if method.startswith('ridge'):return make_pipeline(SimpleImputer(strategy='median'),StandardScaler(),Ridge(alpha=float(method[5:])))
    clf=ExtraTreesRegressor(n_estimators=140,min_samples_leaf=2,max_features=.8,random_state=SEED,n_jobs=1) if method=='trees' else GradientBoostingRegressor(n_estimators=85,max_depth=2,min_samples_leaf=5,learning_rate=.055,loss='huber',random_state=SEED)
    return make_pipeline(SimpleImputer(strategy='median'),clf)
def scoreout(v,target):
    q=10 if target=='load' else 1
    return np.floor(np.clip(v,0,21 if q==10 else 100)*q+.5)/q
def fit(x,y,p,folder):
    out={}
    for name,(target,needed,options) in specs().items():
        ok=(p[needed].notna().all(axis=1)&x.closed)
        if target=='recovery':ok&=p.base>=7
        if name=='workout':ok&=x.events>0
        train=x.train&ok&y[target].notna()
        scores={}
        for i,cols in enumerate(options):
            for method in ['ridge1','ridge20','ridge100','trees','boost']:
                errors=[]
                for a,b in zip(FOLDS,FOLDS[1:]):
                    tr=train&(x.end<=a)
                    va=train&(x.start>=a)&(x.end<=b)
                    assert x.loc[tr,'end'].max()<=x.loc[va,'start'].min()
                    m=model(method).fit(p.loc[tr,cols],y.loc[tr,target])
                    pred=scoreout(m.predict(p.loc[va,cols]),target)
                    errors.extend(abs(y.loc[va,target].values-pred))
                scores[f'{i}/{method}']=float(np.mean(errors))
        best=min(scores,key=scores.get)
        ix,method=best.split('/')
        cols=options[int(ix)]
        m=model(method).fit(p.loc[train,cols],y.loc[train,target])
        idx=x.test&ok
        pred=scoreout(m.predict(p.loc[idx,cols]),target)
        summary=dict(target=target,ntrain=int(train.sum()),crossval=scores,choice=best,features=cols,median=float(y.loc[train,target].median()))
        print(name,best,round(scores[best],3),summary['ntrain'],len(pred),flush=True)
        out[name]=(pd.Series(pred,index=x.index[idx]),summary)
    meta={k:v[1] for k,v in out.items()}
    (folder/'selection.json').write_text(json.dumps(meta,indent=2))
    predictions=pd.DataFrame({k:v[0] for k,v in out.items()})
    predictions.to_csv(folder/'locked_predictions.csv')
    return predictions,meta

def metrics(obs,model):
    err=model-obs
    threshold=1 if obs.name=='load' else 5
    def pct(a):return float(np.mean(a)*100)
    return dict(n=len(obs),mae=float(np.mean(abs(err))),median=float(np.median(abs(err))),p90=float(np.quantile(abs(err),.9)),rmse=float(np.sqrt(np.mean(err**2))),bias=float(np.mean(err)),rho=float(spearmanr(obs,model).statistic) if model.nunique()>1 and obs.nunique()>1 else None,within=pct(abs(err)<=threshold+1e-8),max=float(abs(err).max()))
def ci(dif):
    # Seven consecutive test cycles per moving block. Approximate, conditional on fitted models.
    rng=np.random.default_rng(SEED)
    values=np.asarray(dif)
    n=len(values);k=7
    starts=rng.integers(0,n-k+1,(5000,(n+k-1)//k))
    idx=(starts[:,:,None]+np.arange(k)).reshape(5000,-1)[:,:n]
    return np.quantile(values[idx].mean(axis=1),[.025,.975]).tolist()
def colors(actual,pred):
    a=np.digitize(actual,[34,67])
    b=np.digitize(pred,[34,67])
    return [[int(((a==i)&(b==j)).sum()) for j in range(3)] for i in range(3)]
def evaluate(x,y,p,forecast,choices,folder,meta):
    table=x.loc[x.test,['start','end','wake','events']].join(y).join(p[['oldSleep','oldRecovery','oldLoad']]).join(forecast.add_prefix('pred_'))
    table.to_csv(folder/'test.csv',index=False,encoding='utf-8-sig')
    results={}
    for name in ['sleep','recovery','extra','workout','daily','daily_active','daily_none']:
        key=name.split('_')[0]
        target=choices[key]['target']
        mask=x.test.copy()
        if name=='daily_active':mask&=x.events.gt(0)
        if name=='daily_none':mask&=x.events.eq(0)
        ix=table.index[mask.loc[table.index]&table[target].notna()&table['pred_'+key].notna()]
        obs=y.loc[ix,target];pred=forecast.loc[ix,key]
        old=table.loc[ix,'old'+target.title()]
        baseline=pd.Series(choices[key]['median'],index=ix)
        m=dict(model=metrics(obs,pred),flat=metrics(obs,baseline))
        m['ciMAE']=ci(abs(pred-obs))
        if old.notna().all():
            m['previous']=metrics(obs,old)
            m['ciChange']=ci(abs(pred-obs)-abs(old-obs))
        if target=='recovery':
            m.update(confusion=colors(obs,pred),oldConfusion=colors(obs,old))
        m['months']={}
        for month,df in x.loc[ix].groupby(x.loc[ix,'start'].dt.strftime('%Y-%m')):
            j=df.index
            m['months'][month]=dict(n=len(j),new=float(abs(pred[j]-obs[j]).mean()),old=float(abs(old[j]-obs[j]).mean()) if old[j].notna().all() else None)
        results[name]=m
        print(name,{k:round(v['mae'],3) for k,v in m.items() if isinstance(v,dict) and 'mae' in v},m['model']['n'],m.get('confusion'))
    report=dict(data=meta,metrics=results,models=choices,sklearn=sklearn_version,split=CUT.date().isoformat(),predictions_sha256=hashlib.sha256((folder/'locked_predictions.csv').read_bytes()).hexdigest())
    (folder/'results.json').write_text(json.dumps(report,indent=2,allow_nan=False))
if __name__=='__main__':
    folder=Path(sys.argv[2])
    folder.mkdir(exist_ok=True,parents=True)
    x,y,meta=read(sys.argv[1])
    p=feats(x)
    forecast,choices=fit(x,y.where(x.train),p,folder)
    evaluate(x,y,p,forecast,choices,folder,meta)
