import { authReady, authFetch, isMaintainer } from '/auth.js?v=lan-http-20261203';

const list = document.querySelector('#book-list');
const count = document.querySelector('#book-count');
const notice = document.querySelector('#notice');
const esc = value => String(value).replace(/[&<>"']/g, char => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[char]));
function message(text, error=false) { notice.textContent=text; notice.classList.toggle('error',error); notice.hidden=false; window.scrollTo({top:0,behavior:'smooth'}); }
function formatDate(value) { if(!value)return '尚無'; const date=new Date(value); return Number.isNaN(date.valueOf())?'尚無':date.toLocaleString(); }
function renderBookActions(book, maintainer) {
  const readonlyActions = `<a class="button small primary" href="/viewer.html?code=${encodeURIComponent(book.code)}">檢視</a><a class="button small outline" href="/downloads.html?code=${encodeURIComponent(book.code)}">ZIP 檔案</a>`;
  if (!maintainer) return readonlyActions;
  return `${readonlyActions}<button class="button small outline" data-action="parse" data-code="${esc(book.code)}">解析</button><button class="button small outline" data-action="download" data-code="${esc(book.code)}">下載</button><button class="button small outline" data-action="incomplete" data-code="${esc(book.code)}">檢查</button><button class="button small outline" data-action="zip" data-code="${esc(book.code)}">打包</button><button class="button small outline" data-action="edit" data-code="${esc(book.code)}" data-title="${esc(book.title)}" data-completed="${book.completed}" data-is18-limit="${Boolean(book.is18Limit)}">改書名</button><button class="button small outline" data-action="toggle-completed" data-code="${esc(book.code)}" data-completed="${book.completed}">${book.completed?'標記連載中':'標記完結'}</button><button class="button small outline" data-action="toggle-is18limit" data-code="${esc(book.code)}" data-is18-limit="${Boolean(book.is18Limit)}">${book.is18Limit?'取消 18+':'標記 18+'}</button><button class="button small danger" data-action="delete" data-code="${esc(book.code)}">移除</button>`;
}
async function loadBooks() {
  try {
    const response=await authFetch('/api/books'); if(!response.ok) throw new Error('無法讀取清單');
    const books=await response.json(); count.textContent=books.length;
    const maintainer=isMaintainer();
    const emptyMessage=maintainer
      ? '<div class="empty">清單目前是空的。<br><br><a class="button primary" href="/add-book.html">新增第一本漫畫 →</a></div>'
      : '<div class="empty">清單目前是空的。</div>';
    list.innerHTML=books.length ? books.map(book=>`<article class="book-row"><div class="book-info"><div class="book-title">${esc(book.title||'尚未解析書名')}</div><span class="book-code">CODE / ${esc(book.code)}</span><div class="book-record"><span class="completion ${book.completed?'completed':''}">${book.completed?'已完結':'連載中'}</span><span class="age-limit ${book.is18Limit?'limited':''}">${book.is18Limit?'18+ 限制級':'一般'}</span><span>解析：${esc(formatDate(book.lastParsedAt))}</span><span>下載：${esc(formatDate(book.lastDownloadedAt))}</span></div></div><div class="book-actions">${renderBookActions(book, maintainer)}</div></article>`).join('') : emptyMessage;
  } catch(error) { message(error.message,true); }
}
list.addEventListener('click',async event=>{
  const button=event.target.closest('button[data-action]'); if(!button)return;
  const {action,code}=button.dataset;
  if(action==='edit') { const title=prompt('輸入新的書名',button.dataset.title); if(title===null)return; await run(`/api/books/${encodeURIComponent(code)}`,'PUT',{code,title,completed:button.dataset.completed==='true',is18Limit:button.dataset.is18Limit==='true'},'書名已更新'); return; }
  if(action==='toggle-completed') { const completed=button.dataset.completed!=='true'; await run(`/api/books/${encodeURIComponent(code)}/completion`,'PUT',{completed},completed?'已標記為完結':'已標記為連載中'); return; }
  if(action==='toggle-is18limit') { const is18Limit=button.dataset.is18Limit!=='true'; await run(`/api/books/${encodeURIComponent(code)}/is18limit`,'PUT',{is18Limit},is18Limit?'已標記為 18+ 限制級':'已取消 18+ 限制級標記'); return; }
  if(action==='delete') { if(!confirm(`從清單移除「${button.dataset.code}」？已下載的檔案不會刪除。`))return; await run(`/api/books/${encodeURIComponent(code)}`,'DELETE',null,'已從清單移除'); return; }
  if(['parse','download','zip'].includes(action)) { await enqueueTask(code,action,button); return; }
  const endpoints={incomplete:['GET',`/api/books/${encodeURIComponent(code)}/incomplete`]};
  const [method,url]=endpoints[action]; button.disabled=true; message(`正在${button.textContent} ${code}…`);
  try { const response=await authFetch(url,{method}); const body=await response.json(); if(!response.ok)throw new Error(body.error||'操作失敗'); message(`${button.textContent}完成：${JSON.stringify(body)}`); }
  catch(error){message(error.message,true)} finally{button.disabled=false;}
});
async function enqueueTask(code,type,button) {button.disabled=true;try{const response=await authFetch('/api/tasks',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({bookCode:code,type})});const task=await response.json();if(!response.ok)throw new Error(task.error||'無法建立任務');location.href=`/tasks.html?focus=${encodeURIComponent(task.id)}`}catch(error){message(error.message,true);button.disabled=false}}
async function run(url,method,body,success){try{const response=await authFetch(url,{method,headers:{'Content-Type':'application/json'},body:body?JSON.stringify(body):undefined});if(!response.ok){const data=await response.json();throw new Error(data.error||'操作失敗')}message(success);await loadBooks()}catch(error){message(error.message,true)}}
authReady.then(loadBooks).catch(()=>{});
