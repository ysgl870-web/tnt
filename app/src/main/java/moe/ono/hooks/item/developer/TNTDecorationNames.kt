package moe.ono.hooks.item.developer

/** Rules for QQ VAS metadata. Never apply these to a user's label or a local font file. */
internal object TNTDecorationNames {
    // Keep these expressions compatible with both WebView JavaScript and Kotlin Regex.
    private const val PAGE = "密码|登录|登陆|验证|账号|帐号|安全中心|立即开通|会员|网页无法打开|轻松聊出趣|我的装扮|全部装扮|个性装扮|装扮中心|装扮商城|装扮主页|个性商城|我的字体|全部字体|我的气泡|全部气泡|个性气泡|个性字体|气泡商城|字体商城|详情|立即购买|立即使用|立刻使用|续费|暂不支持|腾讯视频|腾讯充值|返回|取消|确认|客服|帮助|加载中|网络错误|https?:|com[.]tencent|vas_gxh_dress_detail"
    private const val PLACEHOLDER = "^(?:null|undefined|QQ|SVIP|VIP|TNT|装扮|商城|分享|预览|加载失败|(?:QQ)?(?:气泡|字体|bubble|font|vas)[:#-]*[0-9]*|[0-9]+)$"
    private val page = Regex(PAGE, RegexOption.IGNORE_CASE)
    private val placeholder = Regex(PLACEHOLDER, RegexOption.IGNORE_CASE)
    private val whitespace = Regex("[\\s\\u00a0\\u200b-\\u200d\\ufeff\\u3000]+")

    fun clean(value: Any?): String? {
        val name = (value as? String)?.replace(whitespace, " ")?.trim() ?: return null
        val compact = name.replace(" ", "")
        return name.takeIf {
            name.length <= 40 && compact.length >= 2 && compact.any { it.isLetter() } &&
                !page.containsMatchIn(compact) && !placeholder.matches(compact)
        }
    }

    /** Only explicit product-name keys on the identified item; not title, name, theme or subtitle. */
    val bubbleKeys = listOf("bubble_name", "bubbleName", "bubblename", "item_name", "itemName", "itemname",
        "dress_name", "dressName", "goods_name", "goodsName", "product_name", "productName")

    // Used inside both existing detail WebViews. No page-wide text, metadata or images.
    val productScript = """
        function readDecoration(app, target) {
          var type = app === '2' ? 'bubble' : 'font';
          var other = app === '2' ? 'font' : 'bubble';
          var types = [type, 'item', 'dress', 'goods', 'product'];
          var ids = [], names = [], attrs = ['item-id','data-itemid','vt-itemid','data-' + other + '-id'];
          types.forEach(function(k) {
            ids.push(k + '_id', k + 'Id', k + 'id');
            names.push(k + '_name', k + 'Name', k + 'name');
            attrs.push('data-' + k + '-id');
          });
          var images = ['preview_url','previewUrl','image_url','imageUrl','cover_url','coverUrl','pic_url','picUrl','icon_url','iconUrl'];
          var page = /$PAGE/i, placeholder = /$PLACEHOLDER/i;
          function clean(value) {
            if (typeof value !== 'string') return '';
            var name = value.replace(/[\s\u200b-\u200d\ufeff]+/g,' ').trim();
            var compact = name.replace(/ /g,'');
            return compact.length >= 2 && name.length <= 40 && /[A-Za-z\u3400-\u9fff]/.test(compact) &&
              !page.test(compact) && !placeholder.test(compact) ? name : '';
          }
          function matches(value) {
            return (typeof value === 'number' || typeof value === 'string') && String(value).trim() === target;
          }
          function product(root) {
            var budget = 5000, best = null;
            function visit(node, depth, inheritedApp) {
              if (!node || typeof node !== 'object' || depth > 14 || --budget < 0) return;
              var keys = Object.keys(node);
              var categories = ['app_id','appId','appid'].filter(function(k){return node[k] != null;});
              var category = categories.length ? String(node[categories[0]]) : inheritedApp;
              var itemIds = ids.filter(function(k){return node[k] != null;});
              var identified = itemIds.length ? itemIds.every(function(k){return matches(node[k]);}) :
                category === app && matches(node.id);
              if (identified && (!category || category === app) && categories.every(function(k){return String(node[k]) === app;}) &&
                  node[other + 'Id'] == null && node[other + '_id'] == null && node[other + 'id'] == null) {
                var name = '', image = '';
                names.some(function(k){name = clean(node[k]); return !!name;});
                images.some(function(k){
                  var v = node[k];
                  if (typeof v === 'string' && /^https:\/\//i.test(v) && !/avatar|logo/i.test(v)) image = v;
                  return !!image;
                });
                if (name || image) {
                  if (!best) best = {id:target, appId:app, name:'', image:''};
                  if (!best.name) best.name = name;
                  if (!best.image) best.image = image;
                }
              }
              for (var i = 0; i < keys.length && budget > 0; i++) {
                if (best && best.name && (app === '2' || best.image)) break;
                visit(node[keys[i]], depth + 1, category);
              }
            }
            visit(root, 0, '');
            return best;
          }
          function domName() {
            var owner = attrs.map(function(k){return '[' + k + ']';}).join(',');
            var names = types.map(function(k){return '[data-' + k + '-name],.' + k + '-name,.' + k + 'Name';}).join(',');
            function fromAttr(el) {
              for (var n = 0; n < types.length; n++) {
                var name = clean(el.getAttribute('data-' + types[n] + '-name'));
                if (name) return name;
              }
              return '';
            }
            var cards = document.querySelectorAll(owner);
            for (var i = 0; i < cards.length; i++) {
              var el = cards[i];
              if (el.hasAttribute('data-' + other + '-id')) continue;
              var category = el.closest('[data-app-id],[data-appid]');
              if (category && (category.getAttribute('data-app-id') || category.getAttribute('data-appid')) !== app) continue;
              if (!attrs.every(function(k){return !el.hasAttribute(k) || matches(el.getAttribute(k));})) continue;
              var name = fromAttr(el);
              if (name) return name;
              var labels = el.querySelectorAll(names);
              for (var j = 0; j < labels.length; j++) {
                var label = labels[j];
                if (label.closest(owner) !== el) continue;
                name = fromAttr(label) || clean(label.textContent);
                if (name) return name;
              }
            }
            return '';
          }
          return {product:product, domName:domName};
        }
    """.trimIndent()
}
