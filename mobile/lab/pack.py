"""Only generate inside the private build directory. Contains personal parameters."""
import base64, struct, json, zlib, sys, zipfile
from pathlib import Path
def generate(archive, destination):
    with zipfile.ZipFile(archive) as z:
        models=json.loads(z.read("parameters.json"))
    blob=bytearray(b'RIT1')
    def append(fmt,*values):blob.extend(struct.pack('>'+fmt,*values))
    def put(s):
        raw=s.encode('ascii')
        append('H',len(raw))
        blob.extend(raw)
    for name in ['sleep','recovery','workout','daily']:
        m=models[name]
        put(name)
        append('ddH',m['offset'],m.get('factor',0),len(m['features']))
        for i,f in enumerate(m['features']):
            put(f)
            append('dddd',m['fill'][i],*[m[k][i] if k in m else 0 for k in ('center','scale','coef')])
        append('H',len(m.get('trees',[])))
        for tree in m.get('trees',[]):
            append('H',len(tree))
            for node in tree:append('hhhd',*node)
    data=base64.b64encode(zlib.compress(blob,9)).decode()
    code='package local.wearable.tracker;\nfinal class ModelData { static String bytes() { StringBuilder s = new StringBuilder();\n'
    for i in range(0,len(data),16000):
        code+='s.append("'+data[i:i+16000]+'");\n'
    destination.write_text(code+'return s.toString(); } }\n')
if __name__=='__main__': generate(sys.argv[1],Path(sys.argv[2]))
