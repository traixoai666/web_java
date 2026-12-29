import java.sql.*;
public class ReadReceiptData {
 public static void main(String[] args) throws Exception {
  System.setOut(new java.io.PrintStream("output/imagegen/database-receipt-data.txt", java.nio.charset.StandardCharsets.UTF_8));
  try(Connection c=DriverManager.getConnection(System.getenv("DB_URL"),System.getenv("DB_USER"),System.getenv("DB_PASSWORD"))) {
   c.setReadOnly(true);
   String[] queries={
    "select count(*) as sku_count from skus",
    "select id,name from suppliers order by id limit 8",
    "select id,code,name from warehouses order by id limit 5",
    "select s.code,p.name,s.variant,s.unit,s.unit_price from skus s join products p on p.id=s.product_id where p.active=true order by s.id limit 30",
    "select r.id,s.name as supplier,r.total,l.quantity,l.unit_cost,k.code from import_receipts r join suppliers s on s.id=r.supplier_id join import_lines l on l.receipt_id=r.id join skus k on k.id=l.sku_id order by r.id desc,l.id limit 10"};
   for(String q:queries) try(Statement s=c.createStatement();ResultSet r=s.executeQuery(q)) {
    System.out.println("RESULT"); var m=r.getMetaData();
    while(r.next()){for(int i=1;i<=m.getColumnCount();i++) System.out.print(m.getColumnLabel(i)+"="+r.getString(i)+" | ");System.out.println();}
   }
  }
 }
}
