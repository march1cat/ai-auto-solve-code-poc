import { authReady, authFetch, isMaintainer } from '/auth.js?v=lan-http-20261203';

const listNode=document.querySelector('#archive-list');
const countNode=document.querySelector('#archive-count');
const noticeNode=document.querySelector('#download-notice');
const selectNode=document.querySelector('#book-select');
const requestedCode=new URLSearchParams(location.search).get('code');
let books=[];
const esc=value=>String(value??'').replace(/[&<>"']/g,char=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[char]));
function showError(message){noticeNode.textContent=message;noticeNode.classList.add('error');noticeNode.hidden=false}
function formatSize(bytes){if(bytes<1024)return `${bytes} B`;if(bytes<1024*1024)return `${(bytes/1024).toFixed(1)} KB`;return `${(bytes/1024/1024).toFixed(1)} MB`}
function showPrompt(text){countNode.textContent='0';listNode.innerHTML=`<div class="empty">${esc(text)}</div>`}
async function showBook(code){
  noticeNode.hidden=true;
  if(!code){showPrompt('請先選擇一本書。');return}
  const book=books.find(item=>item.code===code);if(!book){showPrompt('找不到這本書。');return}
  showPrompt('正在載入 ZIP 檔案…');
  const url=new URL(location.href);url.searchParams.set('code',code);history.replaceState(null,'',url);
  try{
    const response=await authFetch(`/api/books/${encodeURIComponent(code)}/archives`,{cache:'no-store'});if(!response.ok)throw new Error(`無法讀取 ${code} 的 ZIP 清單`);
    const archives=await response.json();countNode.textContent=archives.length;
    const emptyZip=isMaintainer()
      ? '<div class="empty">這本書目前沒有 ZIP 檔案。請先在漫畫清單執行「打包」。<br><br><a class="button primary" href="/books.html">前往漫畫清單 →</a></div>'
      : '<div class="empty">這本書目前沒有可下載的 ZIP 檔案。<br><br><a class="button primary" href="/books.html">返回漫畫清單 →</a></div>';
    listNode.innerHTML=archives.length?`<article class="book-row archive-book"><div class="book-info"><div class="book-title">${esc(book.title||'尚未解析書名')}</div><span class="book-code">CODE / ${esc(book.code)} · ${archives.length} 個 ZIP 檔案</span><div class="archive-files">${archives.map(archive=>`<div class="archive-file"><span><b>${esc(archive.fileName)}</b><small>${formatSize(archive.sizeBytes)} · ${esc(new Date(archive.lastModified).toLocaleString())}</small></span><button class="button small primary" type="button" data-download-archive="${esc(archive.fileName)}" data-book-code="${esc(book.code)}">下載 ZIP ↓</button></div>`).join('')}</div></div></article>`:emptyZip;
  }catch(error){showError(error.message);showPrompt('無法載入 ZIP 清單。')}
}
listNode.addEventListener('click',async event=>{
  const button=event.target.closest('button[data-download-archive]');if(!button)return;
  const {bookCode,downloadArchive}=button.dataset;const originalText=button.textContent;
  button.disabled=true;button.textContent='下載中…';noticeNode.hidden=true;
  try{
    const response=await authFetch(`/api/books/${encodeURIComponent(bookCode)}/archives/${encodeURIComponent(downloadArchive)}`);
    if(!response.ok)throw new Error(`無法下載 ${downloadArchive}`);
    const blob=await response.blob();const objectUrl=URL.createObjectURL(blob);
    const link=document.createElement('a');link.href=objectUrl;link.download=downloadArchive;document.body.append(link);link.click();link.remove();
    setTimeout(()=>URL.revokeObjectURL(objectUrl),1000);
  }catch(error){showError(error.message)}
  finally{button.disabled=false;button.textContent=originalText}
});
selectNode.addEventListener('change',()=>showBook(selectNode.value));
async function load(){
  try{
    const response=await authFetch('/api/books',{cache:'no-store'});if(!response.ok)throw new Error('無法讀取漫畫清單');
    books=await response.json();
    selectNode.innerHTML='<option value="">請選擇一本書…</option>'+books.map(book=>`<option value="${esc(book.code)}">${esc(book.title||'尚未解析書名')}（${esc(book.code)}）</option>`).join('');
    if(!books.length){selectNode.disabled=true;showPrompt('書籍清單目前是空的，請先新增書籍。');return}
    if(requestedCode&&books.some(book=>book.code===requestedCode)){selectNode.value=requestedCode;await showBook(requestedCode)}else showPrompt('請先選擇一本書，ZIP 檔案會顯示在下方。');
  }catch(error){showError(error.message);showPrompt('無法載入書籍清單。')}
}
authReady.then(load).catch(()=>{});
