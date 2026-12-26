'use strict'
const http=require('node:http'),net=require('node:net'),fs=require('node:fs'),path=require('node:path')
const exec=require('node:util').promisify(require('node:child_process').execFile)
const adb=process.env.FLOWTV_ADB || (fs.existsSync('G:/Android/SDK/platform-tools/adb.exe')?'G:/Android/SDK/platform-tools/adb.exe':'adb')
const host='127.0.0.1',port=18080,origin='http://'+host+':'+port
const token=require('node:crypto').randomBytes(24).toString('hex')
async function run(...args){
  return (await exec(adb,args,{windowsHide:true,timeout:6500})).stdout.trim()
}
async function device(){
  const rows=(await run('devices','-l')).split(/\r?\n/).filter(l=>/\sdevice\s/.test(l))
  const target=process.env.FLOWTV_SERIAL
  const tv=rows.filter(l=>target?l.split(/\s/)[0]===target:/\bdevice:sabrina\b/.test(l))
  if(tv.length!==1)throw Error('offline')
  return tv[0].split(/\s/)[0]
}
async function call(data){
  const serial=await device()
  const local=await run('-s',serial,'forward','tcp:0','localabstract:tv.flowlight.android.sources')
  if(!/^\d+$/.test(local))throw Error('port')
  try{
    return await new Promise((resolve,reject)=>{
      const conn=net.createConnection(+local,host),chunks=[]
      conn.setTimeout(12000,()=>conn.destroy(Error('timeout')))
      conn.on('error',reject)
      conn.on('connect',()=>{
        const head=Buffer.alloc(4);head.writeUInt32BE(data.length)
        conn.write(Buffer.concat([head,data]))
      })
      conn.on('data',chunk=>chunks.push(chunk))
      conn.on('end',()=>{
        try{resolve(JSON.parse(Buffer.concat(chunks).toString()))}catch(err){reject(err)}
      })
    })
  }finally{await run('-s',serial,'forward','--remove','tcp:'+local).catch(()=>{})}
}
const server=http.createServer(async(req,res)=>{
  function send(code,obj){
    res.writeHead(code,{'Content-Type':typeof obj==='string'?'text/html; charset=utf-8':'application/json; charset=utf-8',
      'X-Content-Type-Options':'nosniff','Cache-Control':'no-store','Referrer-Policy':'no-referrer',
      'Content-Security-Policy':"default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-"+token+"'; connect-src 'self'; frame-ancestors 'none'; form-action 'none'; base-uri 'none'"})
    res.end(typeof obj==='string'?obj:JSON.stringify(obj))
  }
  if(req.headers.host!==host+':'+port)return send(403,{})
  if(req.method==='GET' && req.url==='/'){
    return send(200,fs.readFileSync(path.join(__dirname,'index.html'),'utf8').replaceAll('__NONCE__',token))
  }
  if(req.method!=='POST'||req.url!=='/api'||req.headers.origin!==origin||req.headers['x-flow']!==token||req.headers['content-type']!=='application/json')return send(403,{})
  if(!(Number(req.headers['content-length'])<=524288))return send(413,{error:'内容过长，请分批提交'})
  try{
    const chunks=[]
    for await(const chunk of req)chunks.push(chunk)
    const result=await call(Buffer.concat(chunks))
    send(200,result)
  }catch{send(503,{error:'未连接电视。请确认 Chromecast 已打开流光 TV、无线调试已开启，并与电脑在同一网络。'})}
})
server.on('error',()=>process.exit(1))
server.listen(port,host)

