package io.github.sylphs74.pocketsecretary.browser

import org.json.JSONObject

/** WebView で実行する JavaScript（ページの読み取りと操作）。 */
object PageScripts {

    /**
     * 見えている操作可能な要素に番号を振り、AI に渡す要約（JSON）を返す。
     * 各要素に、確定ボタン（confirm）・新規登録（signup）・パスワード欄・カード情報欄の印を付ける。
     */
    val SNAPSHOT = """
(function(){
  var CONFIRM=/(購入|注文|確定|予約|送信|支払|決済|投稿|申し?込|契約|登録する|place order|buy|purchase|order|pay|checkout|confirm|submit|reserve|book now|post|send)/i;
  var SIGNUP=/(新規登録|会員登録|アカウント(を)?作成|無料登録|sign ?up|register|create (an )?account|join now)/i;
  var CC=/(cc-|card|cardnumber|cvc|cvv|security.?code|カード番号|セキュリティコード|有効期限)/i;
  document.querySelectorAll('[data-pj]').forEach(function(e){e.removeAttribute('data-pj');});
  var sel='a[href],button,input,select,textarea,[role=button],[role=link],[role=tab],[role=checkbox],[role=menuitem],[onclick],summary,label[for]';
  var nodes=document.querySelectorAll(sel), out=[], n=0;
  function visible(e){var r=e.getBoundingClientRect();if(r.width<2||r.height<2)return false;var s=getComputedStyle(e);return s.visibility!='hidden'&&s.display!='none'&&s.opacity!='0';}
  function label(e){var t=(e.getAttribute('aria-label')||e.innerText||e.value||e.placeholder||e.alt||e.title||e.name||'').replace(/\s+/g,' ').trim();if(!t&&e.querySelector){var i=e.querySelector('img[alt]');if(i)t=i.alt;}return t.slice(0,80);}
  for(var i=0;i<nodes.length&&n<160;i++){
    var e=nodes[i]; if(!visible(e)||e.disabled) continue;
    if(e.tagName=='INPUT'&&e.type=='hidden') continue;
    n++; e.setAttribute('data-pj',n);
    var tag=e.tagName.toLowerCase(), type=(e.type||'').toLowerCase(), l=label(e);
    var o={id:n,tag:tag,label:l};
    if(type) o.type=type;
    if(tag=='a'&&e.href) o.href=e.href.slice(0,120);
    if((tag=='input'||tag=='textarea')&&type!='password'&&e.value) o.value=String(e.value).slice(0,60);
    if(tag=='select'){o.options=[].slice.call(e.options,0,15).map(function(x){return x.text.trim().slice(0,30);});}
    var attrs=(e.name||'')+' '+(e.id||'')+' '+(e.getAttribute('autocomplete')||'')+' '+(e.placeholder||'')+' '+(e.getAttribute('aria-label')||'');
    if(type=='password') o.password=true;
    if((tag=='input'||tag=='textarea')&&CC.test(attrs)) o.card=true;
    var isBtn=tag=='button'||type=='submit'||type=='button'||e.getAttribute('role')=='button'||tag=='a';
    if(isBtn&&SIGNUP.test(l)) o.signup=true;
    else if((tag=='button'||type=='submit'||e.getAttribute('role')=='button')&&CONFIRM.test(l)) o.confirm=true;
    out.push(o);
  }
  var text=(document.body?document.body.innerText:'').replace(/\n{2,}/g,'\n').slice(0,2500);
  var hasPw=!!document.querySelector('input[type=password]');
  return JSON.stringify({url:location.href,title:document.title,text:text,elements:out,loginForm:hasPw,
    signupPage:SIGNUP.test(document.title+' '+(document.querySelector('h1')||{}).innerText)});
})()
""".trimIndent()

    fun click(id: Int) = """
(function(){var e=document.querySelector('[data-pj="$id"]');if(!e)return 'missing';
e.scrollIntoView({block:'center'});e.focus&&e.focus();e.click();return 'ok';})()
""".trimIndent()

    /** 値を入れ、React などにも伝わるよう input / change イベントを出す。submit なら Enter / フォーム送信。 */
    fun type(id: Int, text: String, submit: Boolean) = """
(function(){var e=document.querySelector('[data-pj="$id"]');if(!e)return 'missing';
e.scrollIntoView({block:'center'});e.focus();
var proto=e.tagName=='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
var setter=Object.getOwnPropertyDescriptor(proto,'value').set;setter.call(e,${JSONObject.quote(text)});
e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));
if($submit){var k={key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true};e.dispatchEvent(new KeyboardEvent('keydown',k));e.dispatchEvent(new KeyboardEvent('keyup',k));
if(e.form){if(e.form.requestSubmit)e.form.requestSubmit();else e.form.submit();}}
return 'ok';})()
""".trimIndent()

    fun select(id: Int, option: String) = """
(function(){var e=document.querySelector('[data-pj="$id"]');if(!e||e.tagName!='SELECT')return 'missing';
var want=${JSONObject.quote(option)};
for(var i=0;i<e.options.length;i++){if(e.options[i].text.trim()==want||e.options[i].value==want){e.selectedIndex=i;
e.dispatchEvent(new Event('change',{bubbles:true}));return 'ok';}}return 'nooption';})()
""".trimIndent()

    fun scroll(down: Boolean) = "window.scrollBy(0, ${if (down) "" else "-"}Math.round(window.innerHeight*0.8));'ok'"

    /**
     * 保存したアカウントでログイン欄を埋める（AI には値を渡さない）。
     * パスワード欄の直前にあるメール・ユーザー名欄にユーザー名を入れる。
     */
    fun fillLogin(username: String, password: String) = """
(function(){var pw=[].slice.call(document.querySelectorAll('input[type=password]')).filter(function(e){var r=e.getBoundingClientRect();return r.width>1&&r.height>1;})[0];
var inputs=[].slice.call(document.querySelectorAll('input')).filter(function(e){var r=e.getBoundingClientRect();
 return r.width>1&&r.height>1&&/^(email|text|tel|)$/.test((e.type||'').toLowerCase());});
var user=null;
if(pw){for(var i=0;i<inputs.length;i++){if(inputs[i].compareDocumentPosition(pw)&Node.DOCUMENT_POSITION_FOLLOWING)user=inputs[i];}}
else{user=inputs.filter(function(e){return /mail|user|login|id|アカウント|メール/i.test((e.name||'')+(e.id||'')+(e.autocomplete||'')+(e.placeholder||''));})[0]||inputs[0];}
function put(e,v){if(!e)return;e.focus();var s=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set;s.call(e,v);
e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));}
if(user)put(user,${JSONObject.quote(username)});
if(pw)put(pw,${JSONObject.quote(password)});
return (user?'user ':'')+(pw?'password':'');})()
""".trimIndent()
}
