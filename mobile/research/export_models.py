"""Portable parameters for each selected model. Run after ritm_benchmark.py with the same arguments."""
from ritm_benchmark import *
import struct,math
def export(m,method,features,key):
    param={'name':key,'features':features,'fill':m[0].statistics_.tolist(),'method':method}
    clf=m[-1]
    if method.startswith('ridge'):
        param.update(center=m[1].mean_.tolist(),scale=m[1].scale_.tolist(),coef=clf.coef_.tolist(),offset=float(clf.intercept_))
    else:
        trees=[]
        for estimator in np.asarray(clf.estimators_,dtype=object).flatten():
            tree=estimator.tree_
            trees.append([[int(tree.children_left[i]),int(tree.children_right[i]),int(tree.feature[i]),float(tree.threshold[i]) if tree.children_left[i]!=-1 else float(tree.value[i,0,0])] for i in range(tree.node_count)])
        param.update(trees=trees,offset=0 if method=='trees' else float(clf.init_.constant_[0,0]),factor=1/len(trees) if method=='trees' else clf.learning_rate)
    return param
def predict(model,features):
    values=[float(features.get(k,np.nan)) for k in model['features']]
    values=[v if math.isfinite(v) else model['fill'][i] for i,v in enumerate(values)]
    score=model['offset']
    if 'coef' in model:
        for i,v in enumerate(values):score+=(v-model['center'][i])/model['scale'][i]*model['coef'][i]
    else:
        values=[struct.unpack('f',struct.pack('f',v))[0] for v in values]
        for tree in model['trees']:
            node=0
            while tree[node][0]>=0:
                l,r,i,t=tree[node]
                node=l if values[i]<=t else r
            score+=tree[node][3]*model['factor']
    q=10 if model['name'] in ['daily','workout'] else 1
    return math.floor(max(0,min(21 if q==10 else 100,score))*q+.5)/q
if __name__=='__main__':
    folder=Path(sys.argv[2])
    x,y,meta=read(sys.argv[1])
    p=feats(x)
    predictors={}
    reference=pd.read_csv(folder/'locked_predictions.csv',index_col=0)
    for name,spec in json.loads((folder/'selection.json').read_text()).items():
        target,needed,_=specs()[name]
        tr=x.train&p[needed].notna().all(axis=1)&y[target].notna()
        if target=='recovery':tr&=p.base.ge(7)
        if name=='workout':tr&=x.events.gt(0)
        cols=spec['features']
        method=spec['choice'].split('/')[1]
        m=model(method).fit(p.loc[tr,cols],y.loc[tr,target])
        portable=export(m,method,cols,name)
        for i,n in reference[name].dropna().items():
            assert n==predict(portable,p.loc[i].to_dict()),(name,i,n)
        print('Portable parity:',name,reference[name].count())
        predictors[name]=portable
    (folder/'parameters.json').write_text(json.dumps(predictors,separators=(',',':'),allow_nan=False))
