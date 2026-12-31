import assert from 'node:assert/strict'
import { execFileSync,spawnSync } from 'node:child_process'
import { mkdtempSync,readFileSync,readdirSync,rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root=fileURLToPath(new URL('../../',import.meta.url))
const scratch=mkdtempSync(join(tmpdir(),'bikepart-production-source-test-'))
const git=(...args)=>execFileSync('git',args,{cwd:root,maxBuffer:16*1024*1024})
const run=(script,args)=>spawnSync(process.execPath,[join(root,'tools/ci',script),...args],{
  cwd:root,encoding:'utf8',env:{...process.env,TMPDIR:scratch}
})
const prepare='prepare-primary-checkout-production.mjs'
try{
  for(const args of [[],['--project','bikepart-staging-97'],['--project','demo-bikepart-ci'],['--project','bikepart-e0528','--deploy']])
    assert.equal(run(prepare,args).status,2)
  assert.equal(run('prepare-primary-checkout-staging.mjs',['--project','bikepart-e0528']).status,2)
  assert.deepEqual(readdirSync(scratch),[])
  const result=run(prepare,['--project','bikepart-e0528'])
  assert.equal(result.status,0,result.stderr)
  const {localArtifact,commit,project,deployed}=JSON.parse(result.stdout)
  assert.equal(commit,git('rev-parse','HEAD').toString().trim())
  assert.equal(project,'bikepart-e0528')
  assert.equal(deployed,false)
  assert.deepEqual(JSON.parse(readFileSync(join(localArtifact,'BUILD_PROVENANCE.json'))),{
    commit,project,codebase:'primary-checkout-production',activationDefault:false,deployed:false
  })
  const config=JSON.parse(readFileSync(join(localArtifact,'firebase.json')))
  assert.deepEqual(config,{functions:[{source:'functions',codebase:'primary-checkout-production',runtime:'nodejs22',ignore:['node_modules','*-debug.log']}]})
  const packaged=JSON.parse(readFileSync(join(localArtifact,'functions/package.json')))
  const original=JSON.parse(git('show',commit+':functions/package.json'))
  assert.deepEqual(packaged,{...original,main:'src/primary-checkout-production-entry.mjs'})
  const committed=git('ls-tree','-r','--name-only','-z',commit,'functions/src','functions/package.json','functions/package-lock.json').toString().split('\0').filter(Boolean)
  const walk=(folder,prefix='')=>readdirSync(folder,{withFileTypes:true}).flatMap(entry=>
    entry.isDirectory()?walk(join(folder,entry.name),prefix+entry.name+'/'):[prefix+entry.name])
  assert.deepEqual(walk(localArtifact).sort(),[...committed,'firebase.json','BUILD_PROVENANCE.json'].sort())
  for(const path of committed.filter(path=>path!=='functions/package.json'))
    assert.deepEqual(readFileSync(join(localArtifact,path)),git('show',commit+':'+path))
  console.log('Production artifact: exact committed source, correct separate entry/codebase, no extra files, inactive by default')
}finally{
  rmSync(scratch,{recursive:true,force:true})
}
