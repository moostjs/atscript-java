```java:no-line-numbers
@RestController
@RequestMapping("/api/products")
class ProductController extends AtTableController<Product> {

  ProductController(Database database) {
    super(Product.TYPE, database);
  }

  @PostMapping("/actions/restock")
  @AtAction(value = "restock", label = "Restock")
  void restock(@ActionId long id, @ActionInput RestockForm form) { … }
}
```
