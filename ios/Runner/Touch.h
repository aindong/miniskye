#import <XCTest/XCTest.h>

NS_ASSUME_NONNULL_BEGIN

/// XCTest's own event layer. The public API waits for the app to go idle and needs about 600 ms per tap.
/// These calls are private, which is fine in a test runner but would never pass App Review.
@interface Touch : NSObject
/// One finger from start to end. The finger rests for `hold` seconds, then moves for `move` seconds.
+ (nullable NSError *)from:(CGPoint)start to:(CGPoint)end hold:(double)hold move:(double)move;
+ (nullable NSError *)type:(NSString *)text;
/// Bundle identifier of the app on screen.
+ (nullable NSString *)frontApp;
@end

NS_ASSUME_NONNULL_END
