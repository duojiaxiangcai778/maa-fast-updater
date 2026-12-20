using System;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;
using System.Collections.Generic;

partial class Helper
{
    static bool isEnd(string p) { return File.Exists(Path.Combine(p,"MaaEnd.exe")); }
    static string binary(string p) { return Path.Combine(p,isEnd(p)?"MaaEnd.exe":"MAA.exe"); }
    static Dictionary<string,object> readEnd(string p) {
        return new JavaScriptSerializer {MaxJsonLength=16777216}.Deserialize<Dictionary<string,object>>(File.ReadAllText(Path.Combine(p,"interface.json")));
    }
    static bool officialEnd(string p) {
        try {
            var m=readEnd(p);
            return (string)m["name"]=="MaaEnd" && (string)m["github"]=="https://github.com/MaaEnd/MaaEnd" &&
                rank((string)m["version"])!=null && !Directory.Exists(Path.Combine(p,"resource_mod"));
        } catch {return false;}
    }
    static string endVersion(string p) {
        try{return ((string)readEnd(p)["version"]).TrimStart('v');}catch{return "未知";}
    }
    static bool beta(string p) {
        string cfg=Path.Combine(p,@"config\mxu-MaaEnd.json");
        if(!File.Exists(cfg))return endVersion(p).Contains("-");
        dynamic x=new JavaScriptSerializer{MaxJsonLength=16777216}.DeserializeObject(File.ReadAllText(cfg));
        return x["settings"]["mirrorChyan"]["channel"]=="beta";
    }
    static Version rank(string s) {
        Match m=Regex.Match(s,@"^v?(\d{1,5})\.(\d{1,5})\.(\d{1,5})(?:-(alpha|beta|rc)\.(\d{1,5}))?$");
        if(!m.Success)return null;
        int kind=Array.IndexOf(new[]{"alpha","beta","rc",""},m.Groups[4].Value);
        return new Version(int.Parse(m.Groups[1].Value),int.Parse(m.Groups[2].Value),int.Parse(m.Groups[3].Value),kind*100000+(kind==3?0:int.Parse(m.Groups[5].Value)));
    }
    static Asset latestEnd(bool preview) {
        string api="https://api.github.com/repos/MaaEnd/MaaEnd/releases";
        using(var a=get(api+(preview?"?per_page=6":"/latest")))
        using(var r=new StreamReader(a.GetResponseStream())){
            var json=new JavaScriptSerializer{MaxJsonLength=16777216}.DeserializeObject(r.ReadToEnd());
            object[] list=preview?(object[])json:new object[]{json};
            Version best=null;Asset found=null;
            foreach(dynamic item in list) {
                string tag=item["tag_name"];Version v=rank(tag);
                if(item["draft"]||v==null||(best!=null&&v<=best)||tag.Contains("-alpha.")||(!preview&&tag.Contains("-")))continue;
                string name="MaaEnd-win-x86_64-"+tag+".zip";
                foreach(dynamic f in item["assets"]) {
                    if(f["name"]!=name)continue;
                    string hash=f["digest"],url=f["browser_download_url"];
                    if(url!="https://github.com/MaaEnd/MaaEnd/releases/download/"+tag+"/"+name||hash==null||!Regex.IsMatch(hash,"^sha256:[a-f0-9]{64}$"))continue;
                    best=v;found=new Asset{name=name,digest=hash.Substring(7),browser_download_url=url,size=(long)f["size"]};
                }
            }
            if(found==null)throw new Exception("未找到可校验的 MaaEnd x64 发布包");
            return found;
        }
    }
    static void unpackEnd(string file,string stage,Asset a) {
        if(hashFile(file)!=a.digest)throw new InvalidDataException("MaaEnd 校验失败");
        using(var zip=ZipFile.OpenRead(file)){
            foreach(var e in zip.Entries){
                if(e.Name=="")continue;
                string rel=e.FullName.Replace('/','\\');
                if(Regex.IsMatch(rel,@"^(config|debug|cache|history|launcher|\.backup|resource_mod|工作记录)(\\|$)",RegexOptions.IgnoreCase))continue;
                var dest=safe(stage,rel);
                Directory.CreateDirectory(Path.GetDirectoryName(dest));
                e.ExtractToFile(dest);
            }
        }
        if(!isEnd(stage)||!officialEnd(stage)||!Directory.Exists(Path.Combine(stage,"resource"))||
            !Directory.Exists(Path.Combine(stage,"maafw"))||a.name!="MaaEnd-win-x86_64-v"+endVersion(stage)+".zip")
            throw new InvalidDataException("MaaEnd 发布包内容不符");
    }
    static string releaseTag(Asset a)
    {
        return Path.GetFileNameWithoutExtension(a.name).Substring("MaaEnd-win-x86_64-".Length);
    }

    bool updateEnd(Target item, int mode, List<string> notes)
    {
        string p = item.Dir;
        ensureUnchanged(item);
        if (mode == 3 || mode == 5) { notes.Add("MaaEnd 资源随本体发布，已跳过"); return false; }
        say("正在检查 MaaEnd " + item.Resources + "…");
        var a = latestEnd(item.Preview);
        string release = releaseTag(a);
        if (rank(release) <= rank(item.Version))
        {
            notes.Add("MaaEnd v" + item.Version + " 无需更新");
            return false;
        }
        if(cancel)throw new OperationCanceledException();
        var file=download(a.browser_download_url,a.name,a.size,a);
        string stage=Path.Combine(home,Guid.NewGuid().ToString("N"));
        try{
            say("正在验证并解压 MaaEnd 本体和资源…");
            unpackEnd(file,stage,a);
            if(cancel)throw new OperationCanceledException();
            var now = inspect(item.Exe);
            if (now.Usable && now.Preview == item.Preview && rank(now.Version) >= rank(release))
            {
                notes.Add("MaaEnd 已由其他程序更新，跳过安装");
                return false;
            }
            ensureUnchanged(item);
            Dispatcher.Invoke(new Action(()=>stop.Visibility=System.Windows.Visibility.Collapsed));
            return apply(stage, item, true) > 0;
        }finally{if(Directory.Exists(stage))Directory.Delete(stage,true);}
    }
}
