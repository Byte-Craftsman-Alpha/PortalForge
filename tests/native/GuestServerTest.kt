package expo.modules.portalhotspot
import java.net.HttpURLConnection
import java.net.URL
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import org.json.JSONObject
import org.json.JSONArray

// Runs against the real, loopback-bound portal implementation, without an Android radio.
fun main(){
  val password="local-test-password";val salt="native-verifier-test"
  val hash=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password.toCharArray(),salt.toByteArray(),60000,256)).encoded.joinToString(""){"%02x".format(it)}
  val account=JSONObject().put("name","tester").put("hash",hash).put("salt",salt).put("enabled",true).put("quota",1.0).put("bandwidth",.1)
  val config=JSONObject().put("html","<h1>Local studio</h1>").put("rules",JSONArray(listOf("user.enabled","user.within_quota"))).put("users",JSONArray().put(account))
  val server=GuestServer("127.0.0.1",config);server.start(3000,true)
  data class Result(val status:Int,val body:String,val cookie:String?)
  fun request(path:String,body:String?=null,cookie:String?=null):Result{
    val conn=URL("http://127.0.0.1:8080$path").openConnection() as HttpURLConnection;conn.connectTimeout=3000;conn.readTimeout=5000
    if(cookie!=null)conn.setRequestProperty("Cookie",cookie)
    if(body!=null){conn.requestMethod="POST";conn.doOutput=true;conn.setRequestProperty("Content-Type","application/x-www-form-urlencoded");conn.outputStream.use{it.write(body.toByteArray())}}
    val status=conn.responseCode;val content=(if(status>=400)conn.errorStream else conn.inputStream)?.bufferedReader()?.use{it.readText()}?:"";val result=Result(status,content,conn.getHeaderField("Set-Cookie")?.substringBefore(';'));conn.disconnect();return result
  }
  try{
    val page=request("/");check(page.status==200&&page.body.contains("Local studio")&&page.body.contains("name=\"password\""));println("PASS native HTML portal")
    check(request("/login","username=tester&password=incorrect").status==401);println("PASS native password rejection")
    val start=System.currentTimeMillis();val login=request("/login","username=tester&password=$password");check(login.status==200&&login.cookie!=null&&login.body.contains("Access granted"));check(System.currentTimeMillis()-start>=50);println("PASS native password authentication and metered response")
    check(request("/",cookie=login.cookie).body.contains("Access granted"));val snap=server.snapshot();check(snap.length()==1&&snap.getJSONObject(0).getString("user")=="tester");check(server.usage().getLong("tester")>0);println("PASS session cookie, device snapshot, byte ledger")
    request("/logout","logout=1",login.cookie);check(!request("/",cookie=login.cookie).body.contains("Access granted"));println("PASS native logout revokes token")
    config.put("rules",JSONArray(listOf("user.username != \"tester\"")));server.update(config);check(request("/login","username=tester&password=$password").status==401);println("PASS user-specific Python condition")
    config.put("rules",JSONArray(listOf("user.bandwidth_mbps < 0.01")));server.update(config);check(request("/login","username=tester&password=$password").status==401);println("PASS numeric policy comparison")
    config.put("rules",JSONArray(listOf("True")));account.put("quota",0.0000001);server.update(config);check(request("/login","username=tester&password=$password").status==401);println("PASS quota enforcement survives reauthentication")
    account.put("quota",2);account.put("enabled",false);server.update(config);check(request("/login","username=tester&password=$password").status==401);println("PASS paused account blocked")
  } finally{server.stop()}
}
