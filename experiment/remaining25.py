"""Audit every ordinary W25 site with exactly one remaining paired profile, on the original host only."""
from argparse import ArgumentParser
from collections import Counter
from pathlib import Path
from tempfile import TemporaryDirectory
import json
import re
import sys
sys.path.insert(0,str(Path.cwd()/"integration"))
from compiler_campaign import execution, part_folder
from compiler_mutation.evidence import save
from compiler_mutation.plan import VERSIONS, digest, file_hash
from compiler_mutation.runner import artifact
from compiler_profile_control import equal, load, restore, sources
from compiler_profile_grade import BLOCKING, current, executed
from compiler_profile_routes import passes
from compiler_profile_shards import aggregate, exact_entries, replay_jobs, run_cases

BUNDLE="7f4630ce37b42e2677ec86b1098a286bba1df80f161a3690fb59c6a058f268de"
PLAN="5053408752e4410272868fa0db9d58b51c7d4efac9403a90153433ae51b5eb74"
RESULTS="f23ead05ceefbd130f4708cb380d94fdccb5889e239b74ba0aeadb9aca51d3c9"
SUMMARY="1e522c02197cef69b5ee60546434fb061ec3c19e5d36c53698c72ea5310581c9"
SELECTION="e858b67a0b938d52a787c200f75bc1d06d07bd6a418391c37ea02ce156003dc9"
ORDINARY={"survived","compiler_error","application_error"}
RESOURCE=re.compile(rb"OutOfMemoryError|StackOverflowError|unable to create native thread|fatal error has been detected|Java heap space")


def select(rows,warnings):
    candidates=[]
    seen=set()
    for row in rows:
        key=row["id"]
        pairs=set(row["paired"])
        old=row["observations"]
        if key in seen or len(row["paired"])!=len(pairs) or not old.keys()<=pairs:
            raise ValueError(f"Unknown, duplicate or unpaired observation for {key}")
        seen.add(key)
        remaining=pairs-old.keys()
        if (row["credit"] or key in warnings or len(remaining)!=1 or not old or
                not {v["status"] for v in old.values()}<=ORDINARY):
            continue
        candidates.append((key,remaining.pop()))
    return candidates


def resource_warnings(folder,rows):
    flagged=set()
    for row in rows:
        for name,trial in row["observations"].items():
            if trial["status"] not in {"compiler_error","application_error"}:continue
            base=folder(row)/row["id"]/name
            files=list(base.glob("*/*/*.log"))
            if not files:raise ValueError(f"Missing logs for {base}")
            if any(RESOURCE.search(f.read_bytes()) for f in files):flagged.add(row["id"])
    return flagged


def classify(scheduled,history,observed,warnings):
    if {r["id"] for r in scheduled}!=observed.keys() or len(scheduled)!=len(observed):
        raise ValueError("Invalid trial membership")
    result={}
    for row in scheduled:
        key=row["id"]
        prior=history[key]
        fresh=observed[key]
        if (len(row["planned"])!=1 or set(row["planned"])!=set(prior["paired"])-prior["observations"].keys()):
            raise ValueError("Replayed profile is not the unique remaining input")
        witness=executed(row,fresh)
        name,=row["planned"]
        if key in warnings or (not witness and fresh[name]["status"] not in ORDINARY):
            conclusion="unresolved"
        elif witness:
            conclusion="new_witness"
        else:
            conclusion="exhausted"
        result[key]=dict(profile=name,conclusion=conclusion,observations=fresh)
    return result


def pins(bundle,archive):
    req=load(bundle/"manifest.json")
    equal(digest(req),BUNDLE,"original control")
    equal(req["launcher"],sources(),"trusted launchers and fixtures from 688acc77")
    equal(BUNDLE,digest(load(archive/"manifest.json")),"historical bundle")
    equal(PLAN,digest(load(archive/"current-plan.json")),"archived compiler plan")
    plan=load(bundle/"compiler/plan.json")
    equal(PLAN,digest(plan),"compiler plan")
    equal(RESULTS,file_hash(archive/"profile-results.json"),"original outcomes")
    equal(SUMMARY,file_hash(archive/"summary.json"),"original evidence")
    old=load(archive/"profile-results.json")
    table=[{k:v for k,v in row.items() if k not in {"observations","credit"}} for row in old]
    equal(digest(table),req["routes"],"original routes")
    grade=current(plan,table,{r["id"]:r["observations"] for r in old},req["profiles"])
    equal(grade,load(archive/"summary.json")["current_score"],"original verdict")
    for row in old:
        observation=executed(row,row["observations"])
        credit=dict(profile=observation[0],witness=observation[1]) if observation else None
        equal(row["credit"],credit,"verified original proof")
    return plan,table,old,grade


def replay_initial(bundle,archive,old,table,before,count):
    if set(archive.glob("part-*"))!={part_folder(archive,i,count) for i in range(count)}:
        raise ValueError("Incomplete original job")
    parts=[]
    for i in range(count):
        folder=part_folder(archive,i,count)
        exact_entries(folder,{"attempts","part.json"})
        raw=folder/"attempts"
        subset=[r for r in table if r["shard"]==i]
        results=replay_jobs(raw,subset,before,bundle/"controls",hybrid=True)
        equal(load(folder/"part.json"),dict(id=BUNDLE,index=i,count=count,results=results,evidence=artifact(raw)),
              "original worker receipt")
        parts.append(results)
    equal(aggregate(table,parts,hybrid=True),{r["id"]:r["observations"] for r in old},"all previous pairs")


def dispatch(args,work):
    bundle=args.bundle.resolve()
    archive=args.archive.resolve()
    plan,table,old,grade=pins(bundle,archive)
    if args.action!="plan":
        equal(execution(90),plan["execution"],"original Java vendor, version, architecture and operating system")
        active,planned,before,_,paths,compiler,jar,count=restore(bundle,BUNDLE,work)
        equal(planned,table,"original coverage and assigned inputs")
        equal(active,plan,"exact build inputs")
        replay_initial(bundle,archive,old,table,before,count)
    warnings=resource_warnings(lambda r:part_folder(archive,r["shard"],48)/"attempts",old)
    pairs=select(old,warnings)
    equal(SELECTION,digest(pairs),"selected final inputs")
    estimate=dict(purpose="W25-last-paired-inputs-no-score",bundle=BUNDLE,plan=PLAN,ledger=RESULTS,summary=SUMMARY,
                  body_count=len(table),selection=SELECTION,sites=len(pairs),profiles=dict(Counter(n for k,n in pairs)),
                  marked_calls=2*sum(passes(n) for _,n in pairs))
    if args.action=="plan":
        print(json.dumps(estimate,indent=2))
        return 0
    out=args.out.resolve()
    for origin in (bundle,archive):
        if out.is_relative_to(origin) or origin.is_relative_to(out):raise ValueError("Keep changed outputs separate")
    chosen=dict(pairs)
    scheduled=[dict(row,planned=[chosen[row["id"]]]) for row in table if row["id"] in chosen]
    raw=out/"attempts"
    launch=None
    if args.action=="run":
        out.mkdir()
        save(out/"plan.json",dict(estimate,requests=pairs))
        launch=run_cases(plan,scheduled,jar,compiler,work,paths,bundle/"controls")
    else:
        exact_entries(out,{"attempts","plan.json","closure.json"})
        equal(load(out/"plan.json"),dict(estimate,requests=pairs),"fresh plan")
    trials=replay_jobs(raw,scheduled,before,bundle/"controls",launch,hybrid=True)
    rows=[dict(row,observations=trials[row["id"]]) for row in scheduled]
    resources=resource_warnings(lambda _:raw,rows)
    conclusions=classify(scheduled,{r["id"]:r for r in old},trials,resources)
    counts=Counter(r["conclusion"] for r in conclusions.values())
    unknown=[]
    for row in old:
        if row["credit"] or not row["paired"] or row["observations"].keys()!=set(row["paired"]):continue
        if row["id"] in warnings or any(o["status"] not in ORDINARY for o in row["observations"].values()):
            unknown.append(row["id"])
    capacity=grade["possible_with_remaining_inputs"]-counts["exhausted"]
    blockers=Counter(event["status"] for record in trials.values() for event in record.values() if event["status"] in BLOCKING)
    result=dict(estimate,minimum=grade["minimum"],original_credit=grade["killed"],
                original_upper=grade["possible_with_remaining_inputs"],original_blockers=grade["blocking"],
                remaining_upper=capacity,including_all_ambiguous_prior_events=capacity+len(unknown),
                ambiguous_prior=unknown,new_blockers=blockers,resources=sorted(resources),outcomes=counts,
                attempts=artifact(raw),results=conclusions)
    if args.action=="run":save(out/"closure.json",result)
    else:equal(load(out/"closure.json"),result,"all last-input evidence")
    print(json.dumps({k:v for k,v in result.items() if k not in {"ambiguous_prior","results"}},indent=2))
    return int(bool(blockers))


def main():
    parser=ArgumentParser(description=__doc__)
    parser.add_argument("action",choices=("plan","run","check"))
    parser.add_argument("--bundle",type=Path,required=True)
    parser.add_argument("--archive",type=Path,required=True)
    parser.add_argument("--out",type=Path,required=True)
    args=parser.parse_args()
    with TemporaryDirectory() as work:return dispatch(args,Path(work))

if __name__=="__main__":raise SystemExit(main())
