package com.venom.officeapp;

/** JavaScript injected into every page: blob downloads go to the Android file saver; layout mode flag. */
final class Hooks {

    private Hooks() {
    }

    static String script() {
        return "(function(){"
                + "if(window.__officeApkHooked)return;window.__officeApkHooked=true;"
                + "var desktop=false;try{desktop=AndroidBridge.uiMode()==='desktop';}catch(e){}window.__officeApkDesktop=desktop;"
                // Desktop ribbon layout: inside the editor, render the page at a narrower-than-desktop width so
                // the whole ribbon fits the phone; the user can pinch-zoom. Other pages use the normal phone width.
                + "var W=560;try{W=AndroidBridge.uiWidth();}catch(e){}"
                + "if(desktop&&window.top===window){var fixVp=function(){var m=document.querySelector('meta[name=viewport]');"
                + "if(!m){m=document.createElement('meta');m.name='viewport';(document.head||document.documentElement).appendChild(m);}"
                + "var inEditor=location.pathname.indexOf('/editor')===0;"
                + "var c=inEditor?'width='+W+', user-scalable=yes, minimum-scale=0.3, maximum-scale=3':"
                + "'width=device-width, initial-scale=1';"
                + "if(m.content!==c)m.content=c;};fixVp();"
                + "new MutationObserver(fixVp).observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['content']});}"
                + "function send(name,blob){var mime=blob.type||'application/octet-stream';"
                + "AndroidBridge.begin(name,mime);var size=blob.size,off=0,step=3*256*1024;"
                + "function next(){if(off>=size){AndroidBridge.end();return;}"
                + "var part=blob.slice(off,off+step);off+=step;var fr=new FileReader();"
                + "fr.onload=function(){var s=fr.result;AndroidBridge.chunk(s.substring(s.indexOf(',')+1));next();};"
                + "fr.readAsDataURL(part);}next();}"
                + "function intercept(a){if(!a||!a.hasAttribute||!a.hasAttribute('download'))return false;"
                + "var href=a.href||'';if(href.indexOf('blob:')!==0&&href.indexOf('data:')!==0)return false;"
                + "var name=a.getAttribute('download')||'document';"
                + "fetch(href).then(function(r){return r.blob();}).then(function(b){send(name,b);});return true;}"
                + "var orig=HTMLAnchorElement.prototype.click;"
                + "HTMLAnchorElement.prototype.click=function(){if(intercept(this))return;return orig.apply(this,arguments);};"
                + "document.addEventListener('click',function(e){var a=e.target&&e.target.closest?e.target.closest('a[download]'):null;"
                + "if(a&&intercept(a)){e.preventDefault();e.stopPropagation();}},true);"
                + "})();";
    }
}
